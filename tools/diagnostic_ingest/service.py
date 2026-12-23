"""Service and read-only diagnostic tooling. Never logs request bodies or credentials."""
import argparse
import base64
from collections import OrderedDict
from datetime import datetime, timezone
import hashlib
from hmac import compare_digest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import re
import sys
from threading import Lock
import time

ROOT = Path(__file__).resolve().parents[2]
CONTRACT = json.loads((ROOT / "app/src/main/assets/diagnostics_contract.json").read_text(encoding="utf-8"))
MAX_REQUEST = 512 * 1024
CHUNK_BYTES = 48 * 1024
MAX_CHUNKS = (MAX_REQUEST + CHUNK_BYTES - 1) // CHUNK_BYTES
LOG_ID = "pokemoniv_reader_diagnostics"
UUID = re.compile(r"[0-9a-f]{8}-[0-9a-f]{4}-[45][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
VERSION = re.compile(r"[0-9]{1,5}(?:\.[0-9]{1,5}){1,3}(?:-debug)?")
OWNER = re.compile(r"[a-z0-9][a-z0-9_-]{0,31}")
HEX = re.compile(r"[0-9a-f]{64}")
PROJECT = re.compile(r"[a-z][a-z0-9-]{4,29}")
RETENTION_MS = 30 * 86_400_000
FIELDS = {"logId","operationId","occurredAtMs","version","build","androidApi","schema",
          "feature","phase","reason","detailCode","events","omittedEvents","redacted"}
EVENT_FIELDS = {"event","phase","elapsedMs","repeat","collected","missing","saved","automatic"}
MAX_EVENTS = 512
LOGGER_SCOPE = "https://www.googleapis.com/auth/logging.write"
READER_SCOPE = "https://www.googleapis.com/auth/logging.read"

class Invalid(ValueError):
    pass

def _unique(pairs):
    out = {}
    for key, value in pairs:
        if key in out:
            raise Invalid("invalid_json")
        out[key] = value
    return out

def load_json(raw):
    try:
        obj = json.loads(raw, object_pairs_hook=_unique, parse_constant=lambda _: None)
    except (ValueError, UnicodeError, RecursionError) as exc:
        raise Invalid("invalid_json") from exc
    return obj

def packed(value):
    return json.dumps(value, separators=(",",":"), sort_keys=True, ensure_ascii=True).encode()

def matches(rx, x):
    return isinstance(x, str) and rx.fullmatch(x) is not None

def bounded(x, lo, hi):
    return type(x) is int and lo <= x <= hi

def normalize(raw, now_ms=None):
    if len(raw) > MAX_REQUEST:
        raise Invalid("too_large")
    row = load_json(raw)
    if not isinstance(row, dict) or set(row) != FIELDS:
        raise Invalid("schema")
    if not all(matches(UUID, row[key]) for key in ("logId","operationId")) or not matches(VERSION,row["version"]):
        raise Invalid("schema")
    now_ms = int(time.time()*1000) if now_ms is None else now_ms
    ranges = {"schema": (1,1), "build": (1,2_147_483_647), "androidApi": (28,250),
              "occurredAtMs":(now_ms-RETENTION_MS+3_600_000,now_ms+120_000), "omittedEvents": (0,1_000_000)}
    if not all(bounded(row[k],*v) for k,v in ranges.items()) or row["redacted"] is not True:
        raise Invalid("schema")
    for key in ("feature","phase","reason","detailCode"):
        if row[key] not in CONTRACT[key]:
            raise Invalid("schema")
    if not isinstance(row["events"],list) or len(row["events"]) > MAX_EVENTS:
        raise Invalid("schema")
    for item in row["events"]:
        if (not isinstance(item,dict) or not {"event","phase","elapsedMs","repeat"} <= set(item) <= EVENT_FIELDS
                or item["event"] not in CONTRACT["event"] or item["phase"] not in CONTRACT["phase"]
                or not bounded(item["elapsedMs"],0,86_400_000) or not bounded(item["repeat"],1,1_000_000)
                or ("automatic" in item and type(item["automatic"]) is not bool)
                or any(k in item and not bounded(item[k],0,100_000) for k in ("collected","missing","saved"))):
            raise Invalid("schema")
    return row

def chunks(row, owner):
    raw = packed(row)
    digest = hashlib.sha256(raw).hexdigest()
    total = (len(raw)+CHUNK_BYTES-1)//CHUNK_BYTES
    if not 1 <= total <= MAX_CHUNKS:
        raise Invalid("too_large")
    timestamp = datetime.fromtimestamp(row["occurredAtMs"]/1000,tz=timezone.utc).isoformat(timespec="milliseconds").replace("+00:00","Z")
    result = []
    for index in range(total):
        doc = {"owner":owner,"logId":row["logId"],"sha256":digest,"index":index,"total":total,
               "feature":row["feature"],"version":row["version"],"bytes":len(raw),
               "data":base64.b64encode(raw[index*CHUNK_BYTES:(index+1)*CHUNK_BYTES]).decode("ascii")}
        iid = hashlib.sha256(packed([owner,row["logId"],digest,index])).hexdigest()
        result.append({"insertId":iid,"timestamp":timestamp,"jsonPayload":doc})
    return result

def reassemble(entries, owner, log_id):
    rows, shape = {}, None
    for e in entries:
        d = e.get("jsonPayload", {})
        if d.get("logId") != log_id or d.get("owner") != owner:
            raise Invalid("unexpected_scope")
        digest,total,size,index=(d.get(k) for k in ("sha256","total","bytes","index"))
        if (not matches(HEX,digest) or not bounded(total,1,MAX_CHUNKS) or not bounded(size,1,MAX_REQUEST)
                or total != (size+CHUNK_BYTES-1)//CHUNK_BYTES or not bounded(index,0,total-1)):
            raise Invalid("invalid_chunk")
        if shape is not None and shape != (digest,total,size,d.get("feature"),d.get("version"),e.get("timestamp")):
            raise Invalid("conflicting_chunks")
        shape = digest,total,size,d.get("feature"),d.get("version"),e.get("timestamp")
        data=d.get("data")
        expected=min(CHUNK_BYTES,size-index*CHUNK_BYTES)
        if not isinstance(data,str) or len(data) != 4*((expected+2)//3):
            raise Invalid("invalid_chunk")
        try:
            part = base64.b64decode(data,validate=True)
        except ValueError as exc:
            raise Invalid("invalid_chunk") from exc
        if len(part)!=expected or (index in rows and rows[index]!=part):
            raise Invalid("conflicting_chunks")
        rows[index]=part
    if shape is None or len(rows)!=shape[1]:
        raise Invalid("missing_chunks")
    raw=b"".join(rows[i] for i in range(shape[1]))
    if hashlib.sha256(raw).hexdigest()!=shape[0]:
        raise Invalid("digest_mismatch")
    row=normalize(raw)
    if (row["logId"],row["feature"],row["version"])!=(log_id,shape[3],shape[4]):
        raise Invalid("invalid_chunk")
    return row

class Ingest:
    """Rate and recent-conflict caches are bounded per replica; read also rejects cold conflicts."""
    def __init__(self, credentials, sink, rate=120, clock=time.monotonic):
        if (not isinstance(credentials,dict) or not credentials or len(credentials)>32
                or any(not matches(OWNER,k) or not matches(HEX,v) for k,v in credentials.items())
                or len(set(credentials.values()))!=len(credentials)):
            raise ValueError("Invalid configured ingest credentials")
        self.credentials, self.sink, self.rate, self.clock = credentials, sink, rate, clock
        self.lock, self.used, self.recent, self.pending = Lock(), {}, OrderedDict(), {}

    def authorize(self, authorization):
        if not isinstance(authorization,str) or not authorization.startswith("Bearer "):
            return None
        token=authorization[7:]
        if not matches(HEX,token):
            return None
        digest=hashlib.sha256(token.encode()).hexdigest()
        return next((k for k,v in self.credentials.items() if compare_digest(v,digest)),None)

    def reserve_rate(self,owner):
        with self.lock:
            minute=int(self.clock()//60)
            prev,used=self.used.get(owner,(minute,0))
            used=used if prev==minute else 0
            if used>=self.rate:
                return False
            self.used[owner]=(minute,used+1)
            return True

    def receive(self, owner, raw):
        row=normalize(raw)
        items=chunks(row,owner)
        digest=items[0]["jsonPayload"]["sha256"]
        key=owner,row["logId"]
        with self.lock:
            if key in self.recent:
                if self.recent[key]!=digest:
                    return 409,{"error":"conflicting_id"}
                return 200,{"logId":row["logId"],"chunks":len(items),"duplicate":True}
            if key in self.pending or len(self.pending)>=24:
                return 503,{"error":"busy"}
            self.pending[key]=digest
        try:
            self.sink.write(items)
        except Exception:
            return 503,{"error":"write_unavailable"}
        else:
            with self.lock:
                self.recent[key]=digest
                if len(self.recent)>2048:
                    self.recent.popitem(last=False)
            return 201,{"logId":row["logId"],"chunks":len(items),"duplicate":False}
        finally:
            with self.lock:
                self.pending.pop(key,None)

class CloudLogging:
    def __init__(self, project, scope, *, session=None, dry_run=False):
        if not matches(PROJECT,project) or scope not in (LOGGER_SCOPE,READER_SCOPE):
            raise ValueError("Invalid project or Cloud Logging scope")
        self.project,self.scope,self.dry_run=project,scope,dry_run
        if session is None:
            import google.auth
            from google.auth.transport.requests import AuthorizedSession
            credentials,_=google.auth.default(scopes=[scope])
            session=AuthorizedSession(credentials)
        self.session=session
        self.log_name=f"projects/{project}/logs/{LOG_ID}"

    def post(self,method,value):
        result=self.session.post("https://logging.googleapis.com/v2/entries:"+method,json=value,timeout=12)
        result.raise_for_status()
        return result.json()

    def write(self,entries):
        if self.scope!=LOGGER_SCOPE:
            raise PermissionError("Read-only")
        self.post("write",{"logName":self.log_name,"resource":{"type":"global","labels":{"project_id":self.project}},
                           "entries":entries,"partialSuccess":False,"dryRun":self.dry_run})

    def _list(self, owner, log_id=None, *, version=None, feature=None, hours=336):
        if (self.scope!=READER_SCOPE or not matches(OWNER,owner)
                or (log_id is not None and not matches(UUID,log_id))
                or not bounded(hours,1,720) or (version is not None and not matches(VERSION,version))
                or (feature is not None and feature not in CONTRACT["feature"])):
            raise Invalid("invalid_filter")
        start=datetime.fromtimestamp(time.time()-hours*3600,tz=timezone.utc).isoformat()
        filters=[f'logName="{self.log_name}"',f'jsonPayload.owner="{owner}"',f'timestamp>="{start}"']
        if log_id is not None:
            filters.append(f'jsonPayload.logId="{log_id}"')
        if version is not None:
            filters.append(f'jsonPayload.version="{version}"')
        if feature is not None:
            filters.append(f'jsonPayload.feature="{feature}"')
        params={"resourceNames":["projects/"+self.project],"filter":" AND ".join(filters),
                "pageSize":50,"orderBy":"timestamp desc"}
        all_entries,tokens=[],set()
        for page in range(20):
            result=self.post("list",params)
            all_entries.extend(result.get("entries",[]))
            token=result.get("nextPageToken")
            if len(all_entries)>200:
                break
            if not token:
                return all_entries,page+1
            if token in tokens:
                break
            tokens.add(token)
            params["pageToken"]=token
        raise Invalid("incomplete_query")

    def fetch(self, owner, log_id, **filters):
        if not matches(UUID,log_id):
            raise Invalid("invalid_filter")
        rows,pages=self._list(owner,log_id,**filters)
        row=reassemble(rows,owner,log_id)
        unique={x["jsonPayload"]["index"] for x in rows}
        return {"pages":pages,"fetchedEntries":len(rows),"uniqueChunks":len(unique),"log":row}

    def index(self, owner, **filters):
        rows,pages=self._list(owner,**filters)
        by_id={}
        for row in rows:
            doc=row.get("jsonPayload",{})
            if doc.get("owner")!=owner or not matches(UUID,doc.get("logId")):
                raise Invalid("unexpected_scope")
            by_id.setdefault(doc["logId"],[]).append(row)
        index=[]
        for iid,entries in by_id.items():
            try:
                row=reassemble(entries,owner,iid)
            except Invalid as exc:
                index.append({"logId":iid,"status":str(exc),"fetchedEntries":len(entries)})
            else:
                index.append({k:row[k] for k in ("logId","operationId","occurredAtMs","version","feature","reason","omittedEvents")}
                             | {"status":"verified","fetchedEntries":len(entries)})
        return {"pages":pages,"fetchedEntries":len(rows),"logCount":len(index),"logs":index}

def make_handler(ingest):
    class Handler(BaseHTTPRequestHandler):
        def setup(self):
            super().setup()
            self.connection.settimeout(8)

        def log_message(self, *_):
            pass

        def send_payload(self,status,doc,*,retry=None):
            raw=packed(doc)
            self.send_response(status)
            self.send_header("Content-Type","application/json")
            self.send_header("Cache-Control","no-store")
            self.send_header("Connection","close")
            if retry:
                self.send_header("Retry-After",str(retry))
            self.send_header("Content-Length",str(len(raw)))
            self.end_headers()
            self.close_connection=True
            self.wfile.write(raw)

        def do_POST(self):
            if self.path!="/v1/diagnostics":
                return self.send_payload(404,{"error":"not_found"})
            if len(self.headers.get_all("Authorization",[])) != 1:
                return self.send_payload(401,{"error":"unauthorized"})
            owner=ingest.authorize(self.headers.get("Authorization"))
            if owner is None:
                return self.send_payload(401,{"error":"unauthorized"})
            if not ingest.reserve_rate(owner):
                return self.send_payload(429,{"error":"rate_limited"},retry=60)
            length=self.headers.get_all("Content-Length",[])
            if (len(length)!=1 or not re.fullmatch(r"[0-9]{1,7}",length[0]) or
                    self.headers.get_all("Transfer-Encoding") or self.headers.get_all("Content-Encoding")):
                return self.send_payload(400,{"error":"invalid_body"})
            content_types=self.headers.get_all("Content-Type",[])
            if len(content_types)!=1 or content_types[0].split(";")[0].strip().lower()!="application/json":
                return self.send_payload(415,{"error":"content_type"})
            size=int(length[0])
            if size>MAX_REQUEST:
                return self.send_payload(413,{"error":"too_large"})
            try:
                raw=self.rfile.read(size)
                if len(raw)!=size:
                    return self.send_payload(400,{"error":"invalid_body"})
                status,body=ingest.receive(owner,raw)
                self.send_payload(status,body,retry=30 if status==503 else None)
            except Invalid as exc:
                self.send_payload(400,{"error":str(exc)})

    return Handler

def main():
    p=argparse.ArgumentParser()
    p.add_argument("mode",choices=("serve","fetch","index"))
    p.add_argument("--project",default=os.getenv("GOOGLE_CLOUD_PROJECT"))
    p.add_argument("--owner")
    p.add_argument("--log-id")
    p.add_argument("--version")
    p.add_argument("--feature",choices=CONTRACT["feature"])
    p.add_argument("--hours",type=int,default=336)
    a=p.parse_args()
    if a.mode in ("fetch","index"):
        try:
            reader=CloudLogging(a.project,READER_SCOPE)
            filters={"version":a.version,"feature":a.feature,"hours":a.hours}
            result=(reader.fetch(a.owner,a.log_id,**filters) if a.mode=="fetch" else reader.index(a.owner,**filters))
        except Invalid as exc:
            print(str(exc),file=sys.stderr)
            return 2
        except Exception:
            print("Cloud Logging read unavailable; no log retrieved",file=sys.stderr)
            return 3
        print(json.dumps(result,ensure_ascii=False))
        return 0
    service=Ingest(json.loads(os.environ["DIAGNOSTIC_TOKEN_DIGESTS"]),CloudLogging(a.project,LOGGER_SCOPE))
    with ThreadingHTTPServer(("0.0.0.0",int(os.getenv("PORT","8080"))),make_handler(service)) as server:
        server.serve_forever()
    return 0

if __name__=="__main__":
    sys.exit(main())
