import unittest
from release_queue_guard import decision, REPO, WORKFLOW
A='a'*40
B='b'*40
C='c'*40
def row(id,sha,status='pending',conclusion=None,**kwargs):
    return dict(dict(id=id, sha=sha, status=status, conclusion=conclusion,
                repo=REPO, workflow=WORKFLOW,event='workflow_dispatch'),**kwargs)
class Gate(unittest.TestCase):
    def expect(self, action, target, rows, *, ids=None, **kwargs):
        actual=decision(target,rows,inventory_complete=True,**kwargs)
        self.assertEqual(actual['action'],action,actual)
        if ids is not None: self.assertEqual(actual['run_ids'],ids,actual)
    def test_a_active_b_pending_c_requested(self):
        # A is running, B is the existing pending dispatch; C must not be sent.
        self.expect('hold',C,[row(101,A,'in_progress'),row(102,B)],ids=(101,102))
    def test_existing_b_exact(self):
        self.expect('hold',B,[row(101,A,'in_progress'),row(102,B)],ids=(101,102),outstanding={'id':102,'sha':B})
    def test_canceled_b_reconcile_by_id(self):
        self.expect('reconcile',C,[row(101,A,'in_progress'),row(102,B,'completed','cancelled')],ids=(102,),outstanding={'id':102,'sha':B})
    def test_missing_run_not_new_request(self):
        self.expect('block',C,[row(101,A,'in_progress')],ids=(102,),outstanding={'id':102,'sha':B})
    def test_id_reused_wrong_sha(self):
        self.expect('block',C,[row(102,A)],ids=(102,),outstanding={'id':102,'sha':B})
    def test_same_sha_success_reconcile_not_distributed(self):
        self.expect('reconcile',B,[row(102,B,'completed','success')],ids=(102,))
    def test_same_sha_failed_no_retry(self):
        self.expect('reconcile',B,[row(102,B,'completed','failure')],ids=(102,))
    def test_unrelated_finished_prepare_only(self):
        self.expect('prepare_owner',C,[row(101,A,'completed','success')])
    def test_wrong_repo_or_workflow(self):
        self.expect('block',C,[row(102,B,repo='other/repo')])
        self.expect('block',C,[row(102,B,workflow='other.yml')])
    def test_wrong_trigger(self):
        self.expect('block',C,[row(102,B,event='pull_request')])
    def test_unknown_state(self):
        self.expect('block',C,[row(102,B,status='unknown')])
    def test_malformed_state_array(self):
        self.expect('block',C,[row(102,B,status=[])],ids=(102,))
    def test_malformed_conclusion_array(self):
        self.expect('block',C,[row(102,B,status='completed',conclusion=[])],ids=(102,))
    def test_malformed_conclusion_dict(self):
        self.expect('block',C,[row(102,B,status='completed',conclusion={})],ids=(102,))
    def test_incomplete_inventory(self):
        self.assertEqual(decision(C,[],inventory_complete=False)['action'],'block')
    def test_unknown_target(self):
        self.expect('block','c',[])
    def test_duplicates(self):
        self.expect('block',C,[row(102,B),row(102,A)])
    def test_no_history_prepare_only(self):
        self.expect('prepare_owner',C,[])
if __name__ == '__main__': unittest.main(verbosity=2)
