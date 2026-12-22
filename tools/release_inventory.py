"""Read-only authoritative workflow inventory adapter. Never dispatch.
The fetcher must execute fixed gh API GETs with normal authorized read access.
"""
import json
import subprocess
from release_queue_guard import REPO,WORKFLOW,valid_sha,valid_run_id

ENDPOINT=f"repos/{REPO}/actions/workflows/android-signed-release.yml"
RUNS_ENDPOINT=ENDPOINT+"/runs?per_page=100"

def _parse(raw):
    if not isinstance(raw,str) or len(raw)>16*1024*1024:
        raise ValueError("Invalid inventory payload")
    return json.loads(raw)

def normalize(metadata,pages):
    if (not isinstance(metadata,dict) or metadata.get("path")!=WORKFLOW or
        not valid_run_id(metadata.get("id")) or
        metadata.get("url")!=f"https://api.github.com/repos/{REPO}/actions/workflows/{metadata['id']}" or
        metadata.get("state")!="active"):
        raise ValueError("Workflow identity is unverified")
    if not isinstance(pages,list) or not pages:
        raise ValueError("Incomplete pages")
    runs=[]
    seen=set()
    total=None
    for index,page in enumerate(pages):
        if (type(page) is not dict or type(page.get("total_count")) is not int or
            page["total_count"]<0 or type(page.get("workflow_runs")) is not list):
            raise ValueError("Invalid workflow page")
        if total is None:
            total=page["total_count"]
        if total!=page["total_count"] or len(page["workflow_runs"])>100:
            raise ValueError("Workflow inventory changed")
        # All nonfinal pages must be full and final page must account for total.
        if index<len(pages)-1 and len(page["workflow_runs"])!=100:
            raise ValueError("Partial workflow page")
        for raw in page["workflow_runs"]:
            if (type(raw) is not dict or not valid_run_id(raw.get("id")) or
                raw["id"] in seen or raw.get("workflow_id")!=metadata["id"] or
                raw.get("event")!="workflow_dispatch" or not valid_sha(raw.get("head_sha")) or
                type(raw.get("repository")) is not dict or raw["repository"].get("full_name")!=REPO or
                raw.get("url")!=f"https://api.github.com/repos/{REPO}/actions/runs/{raw['id']}" or
                not isinstance(raw.get("path"),str) or raw["path"].partition("@")[0]!=WORKFLOW):
                raise ValueError("Invalid or duplicate workflow run")
            actor,trigger=raw.get("actor"),raw.get("triggering_actor")
            eligible=(raw.get("head_branch")=="main" and raw["path"].partition("@")[2] in ("main","refs/heads/main")
                      and type(raw.get("run_attempt")) is int and raw["run_attempt"]==1
                      and type(actor) is dict and actor.get("login")=="jagaimoUK"
                      and type(trigger) is dict and trigger.get("login")=="jagaimoUK")
            seen.add(raw["id"])
            runs.append({"id":raw["id"],"sha":raw["head_sha"],"event":raw["event"],
                         "repo":REPO,"workflow":WORKFLOW,"status":raw.get("status"),
                         "conclusion":raw.get("conclusion"),"eligible":eligible})
    if len(runs)!=total:
        raise ValueError("Workflow inventory count mismatch")
    return runs

def read_inventory(run=subprocess.run):
    """Fetch once; no fallback to cached, partial or filtered inventories."""
    def fetch(args):
        r=run(["gh","api",*args],check=True,capture_output=True,text=True,timeout=30)
        return _parse(r.stdout)
    try:
        meta=fetch([ENDPOINT])
        pages=fetch(["--paginate","--slurp",RUNS_ENDPOINT])
        return {"complete":True,"runs":normalize(meta,pages)}
    except (ValueError,TypeError,KeyError,OSError,subprocess.SubprocessError):
        return {"complete":False,"runs":[]}
