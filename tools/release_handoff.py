"""Persist exactly one manual owner handoff, never dispatch or publish.
Use only trusted full workflow inventory (not an exact-commit-only listing).
A pending owner request without a run ID blocks replacement until reconciled.
"""
from contextlib import closing
from pathlib import Path
import sqlite3
from release_queue_guard import decision, valid_sha, valid_run_id

def _eligible(runs,sha,run_id):
    return isinstance(runs,list) and any(type(r) is dict and r.get("id")==run_id
             and r.get("sha")==sha and r.get("eligible") is True for r in runs)

class Handoffs:
    def __init__(self,path):
        self.path=Path(path)

    def _db(self):
        self.path.parent.mkdir(mode=0o700,parents=True,exist_ok=True)
        self.path.touch(mode=0o600,exist_ok=True)
        return sqlite3.connect(self.path,timeout=5)

    @staticmethod
    def _schema(db):
        db.execute("""CREATE TABLE IF NOT EXISTS handoff(
                   id INTEGER PRIMARY KEY CHECK(id=1), sha TEXT NOT NULL,
                   version INTEGER NOT NULL, run_id INTEGER, state TEXT NOT NULL
                   CHECK(state IN ('await_owner','observed','closed')))""")

        db.execute("CREATE TABLE IF NOT EXISTS prepared_history(sha TEXT PRIMARY KEY, version INTEGER NOT NULL)")

    @staticmethod
    def _current(db):
        row=db.execute("SELECT sha,version,run_id,state FROM handoff WHERE id=1").fetchone()
        return dict(zip(("sha","version","run_id","state"),row)) if row else None

    def prepare(self,target,version,runs,*,complete=False):
        if not valid_sha(target) or type(version) is not int or not 1<=version<=2100000000:
            return {"action":"block","reason":"invalid_target_or_version"}
        try:
            with closing(self._db()) as db,db:
                db.execute("BEGIN IMMEDIATE")
                self._schema(db)
                old=self._current(db)
                if old and old["state"]!="closed":
                    if old["state"]=="await_owner":
                        return {"action":"hold","reason":"owner_handoff_already_outstanding","handoff":old}
                    state=decision(target,runs,inventory_complete=complete,
                                   outstanding={"id":old["run_id"],"sha":old["sha"]})
                    return state|{"handoff":old}
                state=decision(target,runs,inventory_complete=complete)
                if state["action"]!="prepare_owner":
                    return state
                if (old and old["sha"]==target) or db.execute(
                    "SELECT 1 FROM prepared_history WHERE sha=?",(target,)).fetchone():
                    return {"action":"reconcile","reason":"previous_handoff_never_retry"}
                db.execute("INSERT INTO prepared_history VALUES(?,?)",(target,version))
                db.execute("""INSERT INTO handoff VALUES(1,?,?,NULL,'await_owner')
                          ON CONFLICT(id) DO UPDATE SET sha=excluded.sha,version=excluded.version,
                          run_id=NULL,state='await_owner'""",(target,version))
                return {"action":"prepare_owner","reason":"single_handoff_reserved",
                        "handoff":self._current(db)}
        except (sqlite3.Error,OSError):
            return {"action":"block","reason":"handoff_store_unavailable"}

    def observe(self,sha,run_id,runs,*,complete=False):
        """Attach only an independently obtained exact run ID, not first/matching run guesses."""
        if not valid_sha(sha) or not valid_run_id(run_id):
            return False
        state=decision(sha,runs,inventory_complete=complete,outstanding={"sha":sha,"id":run_id})
        if state["action"] not in ("hold","reconcile") or not _eligible(runs,sha,run_id):
            return False
        try:
            with closing(self._db()) as db,db:
                db.execute("BEGIN IMMEDIATE")
                self._schema(db)
                old=self._current(db)
                if not old or old["sha"]!=sha or old["state"]=="closed":
                    return False
                if old["run_id"] is not None:
                    return old["run_id"]==run_id
                db.execute("UPDATE handoff SET run_id=?,state='observed' WHERE id=1",(run_id,))
            return True
        except (sqlite3.Error,OSError):
            return False

    def reconcile(self,sha,run_id,runs,*,complete=False,evidence=None):
        """Call only after independent terminal outcome/readback, never automatically retry.
        Verified terminal may be failed/cancelled (not distributed); success needs
        release/tag/asset/cert/version verification outside this helper.
        """
        if type(evidence) is not dict or not valid_run_id(run_id) or not _eligible(runs,sha,run_id):
            return False
        state=decision(sha,runs,inventory_complete=complete,outstanding={"sha":sha,"id":run_id})
        if state.get("reason")!="prior_handoff_terminal_readback":
            return False
        try:
            with closing(self._db()) as db,db:
                db.execute("BEGIN IMMEDIATE")
                self._schema(db)
                old=self._current(db)
                if old is None or old["sha"]!=sha or old["run_id"]!=run_id or old["state"]!="observed":
                    return False
                terminal=next(r["conclusion"] for r in runs if r["id"]==run_id)
                if terminal=="success":
                    if not (evidence.get("outcome")=="distributed" and evidence.get("sha")==sha
                            and type(evidence.get("version")) is int and evidence["version"]==old["version"]
                            and evidence.get("tag")=="v1.5."+str(old["version"])
                            and evidence.get("certificate_verified") is True
                            and evidence.get("apk_checksum_verified") is True):
                        return False
                elif not (evidence.get("outcome")=="not_distributed"
                          and evidence.get("tag_and_asset_absence_verified") is True):
                    return False
                rc=db.execute("UPDATE handoff SET state='closed' WHERE id=1 AND sha=? AND run_id=? AND state='observed'",
                              (sha,run_id)).rowcount
            return rc==1
        except (sqlite3.Error,OSError):
            return False
