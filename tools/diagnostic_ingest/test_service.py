import hashlib
import http.client
import json
from threading import Thread
import time
import unittest
import uuid

from service import CloudLogging, Ingest, Invalid, LOGGER_SCOPE, READER_SCOPE, ThreadingHTTPServer, chunks, make_handler, normalize, packed, reassemble

TOKEN="a"*64
OWNER="fixture"
LOGID="123e4567-e89b-42d3-a456-426614174000"
OPID="123e4567-e89b-42d3-a456-426614174001"

def payload(event_count=1, **overrides):
    now=int(time.time()*1000)
    return {"logId":LOGID,"operationId":OPID,"occurredAtMs":now,"version":"1.5.1082",
            "build":1082,"androidApi":36,"schema":1,"feature":"BOX","phase":"READING_BOX_PAGE",
            "reason":"PLACEMENT_FAILED","detailCode":"unspecified","omittedEvents":12,"redacted":True,
            "events":[{"event":"BOX_PAGE","phase":"READING_BOX_PAGE","elapsedMs":i,"repeat":4,
                       "automatic":True,"collected":48,"missing":3,"saved":12} for i in range(event_count)],
            **overrides}

class Sink:
    def __init__(self):
        self.rows=[]
        self.fail=False
    def write(self, rows):
        if self.fail:
            raise RuntimeError("do not expose internal errors")
        self.rows.extend(rows)

class HttpTests(unittest.TestCase):
    def setUp(self):
        self.sink=Sink()
        cfg={OWNER:hashlib.sha256(TOKEN.encode()).hexdigest()}
        self.ingest=Ingest(cfg,self.sink,rate=5)
        self.server=ThreadingHTTPServer(("127.0.0.1",0),make_handler(self.ingest))
        self.thread=Thread(target=self.server.serve_forever,daemon=True)
        self.thread.start()

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(1)

    def post(self,raw,token=TOKEN,headers=None):
        c=http.client.HTTPConnection(*self.server.server_address,timeout=3)
        fields={"Content-Type":"application/json", **(headers or {})}
        if token is not None:
            fields["Authorization"]="Bearer "+token
        try:
            c.request("POST","/v1/diagnostics",raw,fields)
            r=c.getresponse()
            return r.status,json.loads(r.read())
        finally:
            c.close()

    def test_accepted_and_idempotent_conflict_rejected(self):
        row=payload(512)
        raw=packed(row)
        self.assertEqual(self.post(raw)[0],201)
        self.assertGreater(len(self.sink.rows),1)
        self.assertEqual(self.post(raw)[0],200)
        self.assertEqual(len(self.sink.rows),len(chunks(row,OWNER)))
        self.assertEqual(self.post(packed({**row,"omittedEvents":1}))[0],409)
        self.assertEqual(reassemble(reversed(self.sink.rows),OWNER,LOGID),row)

    def test_auth_before_body_parsing_and_limits(self):
        self.assertEqual(self.post(b"not json",token=None)[0],401)
        self.assertEqual(self.post(b"not json",token="b"*64)[0],401)
        self.assertEqual(self.post(b"",headers={"Content-Length":"800000"})[0],413)
        self.assertEqual(self.post(b"",headers={"Content-Encoding":"gzip"})[0],400)
        self.assertFalse(self.sink.rows)

    def test_sensitive_unknown_keys_and_values_never_persist(self):
        for row in [payload(nickname="synthetic-name"),payload(reason="SYNTHETIC_PRIVATE"),
                    payload(events=[{"event":"OBSERVED","phase":"OTHER","elapsedMs":0,"repeat":1,"cp":456}]),
                    payload(androidApi=True)]:
            with self.subTest(row=row):
                status,body=self.post(packed(row))
                self.assertEqual((status,body),(400,{"error":"schema"}))
        self.assertFalse(self.sink.rows)

    def test_downstream_retry_and_rate_limit(self):
        raw=packed(payload())
        self.sink.fail=True
        self.assertEqual(self.post(raw),(503,{"error":"write_unavailable"}))
        self.sink.fail=False
        self.assertEqual(self.post(raw)[0],201)
        for _ in range(3):
            self.assertEqual(self.post(raw)[0],200)
        self.assertEqual(self.post(raw)[0],429)

    def test_bad_utf8_json_duplicate_and_expired_rejected(self):
        raw=packed(payload())
        for bad in (b'{"a":1,"a":2}',b'\xff',raw[:-1],packed(payload(occurredAtMs=1))):
            self.assertEqual(self.post(bad)[0],400)

    def raw_post(self, extra_headers):
        # Construct raw framing to ensure the HTTP library does not canonicalize
        # malformed or repeated fields before they reach the handler.
        import socket
        raw = packed(payload())
        headers = [("Host", "localhost"), ("Authorization", "Bearer "+TOKEN),
                   ("Content-Length", str(len(raw))), *extra_headers,
                   ("Connection", "close")]
        wire = b"POST /v1/diagnostics HTTP/1.1\r\n" + b"".join(
            (name+": "+value+"\r\n").encode("ascii") for name,value in headers
        ) + b"\r\n" + raw
        with socket.create_connection(self.server.server_address, timeout=3) as sock:
            sock.sendall(wire)
            response = http.client.HTTPResponse(sock)
            response.begin()
            return response.status, json.loads(response.read())

    def test_empty_content_encoding_rejected(self):
        self.assertEqual(self.raw_post([("Content-Type","application/json"),
                                       ("Content-Encoding","")]),
                         (400,{"error":"invalid_body"}))
        self.assertFalse(self.sink.rows)

    def test_empty_transfer_encoding_rejected(self):
        self.assertEqual(self.raw_post([("Content-Type","application/json"),
                                       ("Transfer-Encoding","")]),
                         (400,{"error":"invalid_body"}))
        self.assertFalse(self.sink.rows)

    def test_repeated_encoding_headers_rejected(self):
        self.assertEqual(self.raw_post([("Content-Type","application/json"),
                                       ("Content-Encoding",""),
                                       ("Content-Encoding","gzip")]),
                         (400,{"error":"invalid_body"}))
        self.assertFalse(self.sink.rows)

    def test_repeated_content_type_rejected(self):
        self.assertEqual(self.raw_post([("Content-Type","application/json"),
                                       ("Content-Type","text/plain")]),
                         (415,{"error":"content_type"}))
        self.assertFalse(self.sink.rows)

    def test_standard_json_charset_works(self):
        self.assertEqual(self.raw_post([("Content-Type","application/json; charset=utf-8")])[0],201)
        self.assertTrue(self.sink.rows)

class ReadTests(unittest.TestCase):
    def test_missing_conflicting_duplicate_and_corrupted_chunks(self):
        row=payload(512)
        entries=chunks(row,OWNER)
        self.assertGreater(len(entries),1)
        self.assertEqual(reassemble(entries+entries,OWNER,LOGID),row)
        with self.assertRaisesRegex(Invalid,"missing_chunks"):
            reassemble(entries[1:],OWNER,LOGID)
        with self.assertRaisesRegex(Invalid,"unexpected_scope"):
            reassemble(entries,"other",LOGID)
        extras=chunks({**row,"omittedEvents":3},OWNER)
        with self.assertRaisesRegex(Invalid,"conflicting_chunks"):
            reassemble(entries+extras,OWNER,LOGID)
        first=entries[0]
        d=first["jsonPayload"]
        encoded=("A" if d["data"][0]!="A" else "B")+d["data"][1:]
        with self.assertRaisesRegex(Invalid,"digest_mismatch"):
            reassemble([{**first,"jsonPayload":{**d,"data":encoded}}]+entries[1:],OWNER,LOGID)

    def test_cold_restart_stable_insert_ids_and_same_timestamp(self):
        row=payload(512)
        new=chunks(normalize(packed(row)),OWNER)
        self.assertEqual(new,chunks(row,OWNER))
        self.assertNotEqual(new[0]["insertId"],chunks(row,"other")[0]["insertId"])
        self.assertLess(max(len(packed(x)) for x in new),256*1024)

    def test_read_only_pagination_bound_and_scope(self):
        row=payload(512)
        docs=chunks(row,OWNER)
        class Session:
            def __init__(self,repeat=False):
                self.params=[]
                self.repeat=repeat
            def post(self,url,json,timeout):
                self.params.append((url,dict(json),timeout))
                p=len(self.params)
                result=({"entries":[],"nextPageToken":"start"} if p==1 or self.repeat
                        else {"entries":[docs[0]],"nextPageToken":"next"} if p==2
                        else {"entries":docs})
                return type("Response",(),{"json":lambda self:result,"raise_for_status":lambda self:None})()
        fake=Session()
        api=CloudLogging("fixture-project",READER_SCOPE,session=fake)
        out=api.fetch(OWNER,LOGID,feature="BOX",version="1.5.1082")
        self.assertEqual((out["pages"],out["uniqueChunks"],out["log"]),(3,len(docs),row))
        self.assertIn('jsonPayload.owner="fixture"',fake.params[0][1]["filter"])
        self.assertEqual(fake.params[1][1]["pageToken"],"start")
        index=CloudLogging("fixture-project",READER_SCOPE,session=Session()).index(OWNER,hours=2)
        self.assertEqual(index["logCount"],1)
        self.assertEqual(index["logs"][0]["status"],"verified")
        self.assertNotIn("events",index["logs"][0])
        self.assertNotIn("data",index["logs"][0])

        with self.assertRaises(Invalid):
            api.fetch('a" OR logName="b',LOGID)
        with self.assertRaises(PermissionError):
            api.write(docs)
        with self.assertRaises(Invalid):
            CloudLogging("fixture-project",LOGGER_SCOPE,session=fake).fetch(OWNER,LOGID)
        with self.assertRaisesRegex(Invalid,"incomplete_query"):
            CloudLogging("fixture-project",READER_SCOPE,session=Session(True)).fetch(OWNER,LOGID)

if __name__=="__main__":
    unittest.main()
