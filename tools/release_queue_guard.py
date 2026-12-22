"""Read-only decision for owner signing; cannot dispatch or mutate a workflow."""
import re

REPO = 'jagaimoUK/PokemonIVReader-public-ci'
WORKFLOW = '.github/workflows/android-signed-release.yml'
SHA = re.compile(r'[0-9a-f]{40}')
ACTIVE = frozenset(('queued', 'pending', 'in_progress', 'waiting', 'requested'))
TERMINAL = frozenset(('success','failure','cancelled','skipped','timed_out','action_required','neutral','stale','startup_failure'))

def valid_run_id(value):
    return type(value) is int and 1 <= value <= 2**63-1

def valid_sha(value):
    return isinstance(value, str) and SHA.fullmatch(value) is not None

def decision(target, runs, *, inventory_complete=False, outstanding=None):
    """Run records must be from a paginated, repository/workflow-scoped read.
    outstanding: previously recorded manual handoff (its exact SHA/run ID);
    never infer it from a version, release name, or CI green check.
    """
    def result(action, reason, run_ids=()):
        return {'action':action, 'reason':reason, 'run_ids':tuple(run_ids)}
    if not valid_sha(target) or inventory_complete is not True or not isinstance(runs, list):
        return result('block','unknown_inventory_or_target')
    by_id={}
    for run in runs:
        if not isinstance(run,dict):
            return result('block','invalid_run')
        rid=run.get('id')
        if (not valid_run_id(rid) or rid in by_id or
            run.get('repo')!=REPO or run.get('workflow')!=WORKFLOW or
            run.get('event')!='workflow_dispatch' or not valid_sha(run.get('sha'))):
            return result('block','invalid_run_identity')
        status=run.get('status')
        conclusion=run.get('conclusion')
        if not isinstance(status, str) or (conclusion is not None and not isinstance(conclusion, str)):
            return result('block','unrecognized_run_state',(rid,))
        if (status not in ACTIVE and status!='completed') or (status in ACTIVE and conclusion is not None) or (status=='completed' and conclusion not in TERMINAL):
            return result('block','unrecognized_run_state',(rid,))
        by_id[rid]=run
    if outstanding is not None:
        if not isinstance(outstanding,dict) or not valid_sha(outstanding.get('sha')) or not valid_run_id(outstanding.get('id')):
            return result('block','invalid_handoff')
        run=by_id.get(outstanding['id'])
        if not run or run['sha']!=outstanding['sha']:
            return result('block','handoff_missing_or_changed',(outstanding['id'],))
        if run['status']=='completed':
            return result('reconcile','prior_handoff_terminal_readback',(run['id'],))
    active=sorted((r for r in by_id.values() if r['status'] in ACTIVE),key=lambda r:r['id'])
    if active:
        return result('hold','existing_signing_run_or_queue',tuple(r['id'] for r in active))
    same=sorted((r['id'] for r in by_id.values() if r['sha']==target))
    if same:
        return result('reconcile','same_target_history_not_a_retry',same)
    return result('prepare_owner','no_known_conflict_not_authorization')
