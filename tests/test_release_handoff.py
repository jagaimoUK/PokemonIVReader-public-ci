from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from release_handoff import Handoffs
from release_queue_guard import REPO,WORKFLOW
A="a"*40
B="b"*40
def run(rid,sha,status="queued",conclusion=None,eligible=True):
    return dict(id=rid,sha=sha,status=status,conclusion=conclusion,repo=REPO,
                workflow=WORKFLOW,event="workflow_dispatch",eligible=eligible)
def evidence(sha,version):
    return dict(outcome="distributed",sha=sha,version=version,tag=f"v1.5.{version}",certificate_verified=True,apk_checksum_verified=True)
CANCELLED={"outcome":"not_distributed","tag_and_asset_absence_verified":True}
class HandoffTests(unittest.TestCase):
    def setUp(self):
        self.tmp=self.enterContext(TemporaryDirectory())
        self.path=Path(self.tmp)/"test.sqlite3"
        self.h=Handoffs(self.path)
    def test_no_duplicate_pre_dispatch_even_after_restart(self):
        self.assertEqual(self.h.prepare(A,1098,[],complete=True)["action"],"prepare_owner")
        h=Handoffs(self.path)
        self.assertEqual(h.prepare(A,1098,[],complete=True)["action"],"hold")
        self.assertEqual(h.prepare(B,1099,[],complete=True)["action"],"hold")
    def test_two_concurrent_calls_only_one_can_reserve(self):
        with ThreadPoolExecutor(max_workers=2) as ex:
            outcomes=list(ex.map(lambda s:Handoffs(self.path).prepare(s,1098,[],complete=True)["action"],[A,B]))
        self.assertEqual(sorted(outcomes),["hold","prepare_owner"])
    def test_incomplete_list_does_not_reserve(self):
        self.assertEqual(self.h.prepare(A,1098,[],complete=False)["action"],"block")
        self.assertEqual(self.h.prepare(A,1098,[],complete=True)["action"],"prepare_owner")
    def test_pending_existing_run_holds(self):
        self.assertEqual(self.h.prepare(B,1099,[run(1,A)],complete=True)["action"],"hold")
        self.assertEqual(self.h.prepare(B,1099,[],complete=True)["action"],"prepare_owner")
    def test_bind_wrong_id_sha_or_incomplete(self):
        self.h.prepare(A,1098,[],complete=True)
        self.assertFalse(self.h.observe(B,1,[run(1,B)],complete=True))
        self.assertFalse(self.h.observe(A,1,[run(2,A)],complete=True))
        self.assertFalse(self.h.observe(A,1,[run(1,A)],complete=False))
        self.assertTrue(self.h.observe(A,1,[run(1,A)],complete=True))
        self.assertTrue(self.h.observe(A,1,[run(1,A)],complete=True))
        self.assertFalse(self.h.observe(A,2,[run(1,A),run(2,A)],complete=True))
    def test_success_does_not_unlock_without_verified_readback(self):
        self.h.prepare(A,1098,[],complete=True)
        self.h.observe(A,1,[run(1,A)],complete=True)
        done=[run(1,A,"completed","success")]
        self.assertEqual(self.h.prepare(B,1099,done,complete=True)["action"],"reconcile")
        self.assertFalse(self.h.reconcile(A,1,done,complete=True))
        self.assertFalse(self.h.reconcile(A,1,done,complete=True,evidence=evidence(A,1099)))
        self.assertFalse(self.h.reconcile(A,1,[run(1,A,"completed","success",eligible=False)],complete=True,evidence=evidence(A,1098)))
        self.assertTrue(self.h.reconcile(A,1,done,complete=True,evidence=evidence(A,1098)))
        self.assertEqual(self.h.prepare(A,1098,done,complete=True)["action"],"reconcile")
        self.assertEqual(self.h.prepare(B,1099,done,complete=True)["action"],"prepare_owner")
    def test_prior_target_history_not_reissued_after_later_handoff(self):
        self.h.prepare(A,1098,[],complete=True)
        self.h.observe(A,1,[run(1,A)],complete=True)
        self.h.reconcile(A,1,[run(1,A,"completed","success")],complete=True,evidence=evidence(A,1098))
        self.assertEqual(self.h.prepare(A,1098,[],complete=True)["action"],"reconcile")
        self.h.prepare(B,1099,[],complete=True)
        self.h.observe(B,2,[run(2,B)],complete=True)
        self.h.reconcile(B,2,[run(2,B,"completed","success")],complete=True,evidence=evidence(B,1099))
        self.assertEqual(self.h.prepare(A,1098,[],complete=True)["action"],"reconcile")
    def test_non_owner_feature_or_rerun_cannot_bind(self):
        self.h.prepare(A,1098,[],complete=True)
        self.assertFalse(self.h.observe(A,1,[run(1,A,"completed","skipped",eligible=False)],complete=True))
        self.assertFalse(self.h.observe(A,2**64,[run(2**64,A)],complete=True))
    def test_terminal_rebind_and_missing_fail_closed(self):
        self.h.prepare(A,1098,[],complete=True)
        self.h.observe(A,1,[run(1,A)],complete=True)
        self.assertEqual(self.h.prepare(B,1099,[],complete=True)["action"],"block")
        self.assertFalse(self.h.reconcile(A,1,[run(1,A)],complete=True,evidence=CANCELLED))
        self.assertFalse(self.h.reconcile(A,1,[run(1,B,"completed","cancelled")],complete=True,evidence=CANCELLED))
        self.assertTrue(self.h.reconcile(A,1,[run(1,A,"completed","cancelled")],complete=True,evidence=CANCELLED))
        self.assertEqual(self.h.prepare(A,1098,[run(1,A,"completed","cancelled")],complete=True)["action"],"reconcile")
if __name__=="__main__":unittest.main(verbosity=2)
