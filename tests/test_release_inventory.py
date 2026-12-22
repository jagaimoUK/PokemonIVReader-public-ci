import json
from types import SimpleNamespace
from unittest.mock import Mock
import unittest
from release_inventory import ENDPOINT,RUNS_ENDPOINT,normalize,read_inventory
from release_queue_guard import REPO,WORKFLOW,decision
ID=12345
A="a"*40
B="b"*40
def metadata(**kw):
    return dict(id=ID,path=WORKFLOW,state="active",
                url=f"https://api.github.com/repos/{REPO}/actions/workflows/{ID}")|kw
def run(id,sha=A,**kw):
    return dict(id=id,head_sha=sha,event="workflow_dispatch",workflow_id=ID,path=WORKFLOW+"@main",
                repository={"full_name":REPO},url=f"https://api.github.com/repos/{REPO}/actions/runs/{id}",
                status="completed",conclusion="success",head_branch="main",run_attempt=1,
                actor={"login":"jagaimoUK"},triggering_actor={"login":"jagaimoUK"})|kw
def page(rows,total=None):
    return {"total_count":len(rows) if total is None else total,"workflow_runs":rows}
class InventoryTests(unittest.TestCase):
    def test_complete_exact_workflow_and_active_other_commit(self):
        rows=normalize(metadata(),[page([run(1),run(2,B,status="queued",conclusion=None)])])
        self.assertEqual(decision(A,rows,inventory_complete=True)["action"],"hold")
    def test_second_page(self):
        self.assertEqual(len(normalize(metadata(),[page([run(i) for i in range(1,101)],101),page([run(101)],101)])),101)
    def test_partial_or_changing_pages_fail_closed(self):
        for pages in ([page([run(1)],2)],[page([run(1)],2),page([run(2)],2)],
                      [page([run(i) for i in range(1,101)],101),page([run(101)],102)],[]):
            with self.assertRaises(ValueError):normalize(metadata(),pages)
    def test_invalid_identity_and_duplicate(self):
        for wrong in (run(1,workflow_id=ID+1),run(1,repository={"full_name":"wrong/repo"}),
                      run(1,event="push"),run(1,path="other.yml"),run(1,url="https://wrong.invalid/")):
            with self.assertRaises(ValueError):normalize(metadata(),[page([wrong])])
        with self.assertRaises(ValueError):normalize(metadata(),[page([run(1),run(1)])])
        with self.assertRaises(ValueError):normalize(metadata(path="bad.yml"),[page([])])
    def test_fixed_gets_and_empty_complete_inventory(self):
        mock=Mock(side_effect=[SimpleNamespace(stdout=json.dumps(metadata())),
                               SimpleNamespace(stdout=json.dumps([page([])]))])
        result=read_inventory(mock)
        self.assertEqual(result,{"complete":True,"runs":[]})
        self.assertEqual(mock.call_args_list[0].args[0],["gh","api",ENDPOINT])
        self.assertEqual(mock.call_args_list[1].args[0],["gh","api","--paginate","--slurp",RUNS_ENDPOINT])
    def test_branch_rerun_actor_eligibility_and_bad_integer(self):
        for kw in (dict(head_branch="feature"),dict(path=WORKFLOW+"@feature"),dict(run_attempt=2),
                   dict(actor={"login":"other"}),dict(triggering_actor={"login":"other"})):
            rows=normalize(metadata(),[page([run(1,**kw)])])
            self.assertFalse(rows[0]["eligible"])
        self.assertTrue(normalize(metadata(),[page([run(1)])])[0]["eligible"])
        with self.assertRaises(ValueError):normalize(metadata(),[page([run(2**64)])])
    def test_failed_or_truncated_inventory(self):
        mock=Mock(side_effect=[SimpleNamespace(stdout=json.dumps(metadata())),
                               SimpleNamespace(stdout=json.dumps([page([run(1)],2)]))])
        self.assertEqual(read_inventory(mock),{"complete":False,"runs":[]})
        self.assertEqual(read_inventory(Mock(side_effect=OSError("fixture"))),{"complete":False,"runs":[]})
if __name__=="__main__":unittest.main(verbosity=2)
