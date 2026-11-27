import importlib.util, pathlib, unittest
s=importlib.util.spec_from_file_location('modes',pathlib.Path(__file__).with_name('compare-agent-execution-modes.py'));m=importlib.util.module_from_spec(s);s.loader.exec_module(m)
class ModeGateTest(unittest.TestCase):
 def manifest(self):
  return dict(policyVersion=m.POLICY['version'],frozenAt='2026-10-04T00:00:00Z',developmentDatasetHash='development',heldoutDatasetHash='heldout',simplifiedBaseline='SINGLE_LLM',catalogHash='catalog',triggerDatasetHash='trigger',developmentRunsHash=m.digest(self.development()))
 def triggers(self):
  return [dict(caseId=str(i),reviewSource='HUMAN',reviewer='fixture-only',expected=['DIRECT','CLARIFY','EXPERT'][i%3],actual=['DIRECT','CLARIFY','EXPERT'][i%3],extraModelRequests=1 if i%3==2 else 0,datasetHash='trigger',catalogHash='catalog',inputHash='trigger-'+str(i),sourceGroup='trigger-source-'+str(i),runAt='2026-10-05T00:00:00Z') for i in range(12)]
 def development(self):
  return [dict(caseId="dev-"+str(n),mode=mode,inputHash="dev-input-"+str(n),poolHash="dev-pool-"+str(n),sourceGroup="dev-source-"+str(n),datasetHash="development",split="DEVELOPMENT",runAt="2026-10-03T00:00:00Z",reviewSource="HUMAN",blindReview=True,reviewer="fixture-only",accepted=mode=="SINGLE_LLM",elapsedMs=1000,cost=.01,pricingSource="fixture-only",usageReported=True,catalogHash="catalog") for n in range(10) for mode in m.SIMPLE_MODES]
 def rows(self,human=True):
  return [dict(caseId=str(n),mode=mode,inputHash='same-'+str(n),poolHash='pool-'+str(n),catalogHash='catalog',sourceGroup='source-'+str(n),datasetHash='heldout',split='HOLDOUT',runAt='2026-10-05T00:00:00Z',elapsedMs=1000,modelRequests=1 if mode=='DIRECT' else 2,totalTokens=1000,cost=.01,currency='fixture-only',usageReported=True,pricingSource='fixture-only',measurementScope='END_TO_END',customerWrites=0,contractViolations=0,accepted=(mode=='LLM_CHILDREN' or n%2==0),reviewSource='HUMAN' if human else 'MODEL',blindReview=True,reviewer='fixture-only') for n in range(30) for mode in m.MODES]
 def report(self,rows=None,manifest=None,triggers=None):
  return m.compare(rows if rows is not None else self.rows(),manifest if manifest is not None else self.manifest(),triggers if triggers is not None else self.triggers(),self.development())
 def blocked(self,rows):self.assertEqual(self.report(rows)['decision'],'KEEP_CURRENT_MODE')
 def test_model_judgments_cannot_enable_llm_children(self):self.blocked(self.rows(False))
 def test_valid_four_arm_paired_evidence_passes(self):self.assertEqual(self.report()['decision'],'ELIGIBLE_FOR_ISOLATED_CANARY')
 def test_missing_arm_fails(self):self.blocked([r for r in self.rows() if r['mode']!='SINGLE_LLM'])
 def test_side_effects_or_unequal_input_fails(self):
  rows=self.rows();rows[0]['customerWrites']=1;rows[1]['inputHash']='different';self.blocked(rows)
 def test_unequal_pools_fail(self):
  rows=self.rows();rows[0]['poolHash']='different';self.blocked(rows)
 def test_slow_or_expensive_fails(self):
  for field,value in [('elapsedMs',100000),('cost',.1)]:
   rows=self.rows()
   for r in rows:
    if r['mode']=='LLM_CHILDREN':r[field]=value
   self.blocked(rows)
 def test_missing_usage_or_blind_review_fails(self):
  for field in ['cost','blindReview','usageReported','runAt','customerWrites']:
   rows=self.rows();rows[0].pop(field);self.blocked(rows)
 def test_failed_zero_charge_runs_are_included_only_with_receipt(self):
  rows=self.rows()
  for r in rows:
   if r['caseId']=='0':r.update(accepted=False,totalTokens=0,cost=0)
  self.blocked(rows)
  for r in rows:
   if r['caseId']=='0':r['zeroUsageReceipt']='fixture-provider-confirmation'
  self.assertEqual(self.report(rows)['decision'],'ELIGIBLE_FOR_ISOLATED_CANARY')
 def test_same_source_repeats_not_independent(self):
  rows=self.rows()
  for r in rows:r['sourceGroup']='one-photo'
  self.blocked(rows)
 def test_beating_direct_but_not_single_llm_fails(self):
  rows=self.rows()
  for r in rows:
   if r['mode']=='SINGLE_LLM':r['accepted']=True
  self.blocked(rows)
 def test_gain_with_uncertain_interval_fails(self):
  rows=self.rows()
  for r in rows:
   r['accepted']=int(r['caseId'])<16 if r['mode']=='LLM_CHILDREN' else int(r['caseId'])>=16
  report=self.report(rows);self.assertEqual(report['decision'],'KEEP_CURRENT_MODE');self.assertLessEqual(report['confidenceIntervals']['DIRECT']['lower'],0)
 def test_freeze_missing_or_after_runs_fails(self):
  self.assertEqual(m.compare(self.rows())['decision'],'KEEP_CURRENT_MODE')
  manifest=self.manifest();manifest['frozenAt']='2026-10-06T00:00:00Z';self.assertEqual(self.report(manifest=manifest)['decision'],'KEEP_CURRENT_MODE')
 def test_simple_request_cannot_call_expert(self):
  triggers=self.triggers();triggers[0]['extraModelRequests']=1;self.assertEqual(self.report(triggers=triggers)['decision'],'KEEP_CURRENT_MODE')
 def test_trigger_errors_fail(self):
  triggers=self.triggers();triggers[0]['actual']='EXPERT';self.assertEqual(self.report(triggers=triggers)['decision'],'KEEP_CURRENT_MODE')
 def test_frozen_baseline_must_be_selected_from_raw_development(self):
  manifest=self.manifest();manifest['simplifiedBaseline']='DIRECT'
  self.assertEqual(self.report(manifest=manifest)['decision'],'KEEP_CURRENT_MODE')
 def test_changed_development_evidence_fails(self):
  dev=self.development();dev[0]['accepted']=not dev[0]['accepted']
  self.assertEqual(m.compare(self.rows(),self.manifest(),self.triggers(),dev)['decision'],'KEEP_CURRENT_MODE')
 def test_development_photo_cannot_leak_to_heldout(self):
  rows=self.rows()
  for row in rows:
   if row['caseId']=='0':row['sourceGroup']='dev-source-0'
  self.blocked(rows)
 def test_wrong_release_catalog_fails(self):
  rows=self.rows();rows[0]['catalogHash']='different';self.blocked(rows)
 def test_trigger_execution_must_follow_freeze(self):
  triggers=self.triggers();triggers[0]['runAt']='2026-10-03T00:00:00Z'
  self.assertEqual(self.report(triggers=triggers)['decision'],'KEEP_CURRENT_MODE')
if __name__=='__main__':unittest.main()
