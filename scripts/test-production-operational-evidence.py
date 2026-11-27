import copy,importlib.util,pathlib,unittest
s=importlib.util.spec_from_file_location('ops',pathlib.Path(__file__).with_name('production-operational-evidence.py'))
m=importlib.util.module_from_spec(s);s.loader.exec_module(m)

class OperationalEvidenceTest(unittest.TestCase):
 def bundle(self):return dict(jarSha256='a'*64,catalogSha256='b'*64,enabledPaidCapabilities=['CHAT','IMAGE_EDIT'])
 def report(self,name):
  return dict(schema='single-store-operation-evidence-v1',check=name,jarSha256='a'*64,catalogSha256='b'*64,
              observedAt='2026-10-05T03:00:00Z',operator='unit-test-only',evidenceKind='REAL_INFRA')
 def cases(self,name):
  r=self.report(name);r['cases']=[dict(id=k,traceRef='fixture-trace',observedAt=r['observedAt'],
      assertions=[dict(name='fixture-contract',observed=True,expected=True)]) for k in sorted(m.CASE_CONTRACTS[name])]
  return r
 def capacity(self):
  r=self.report('CAPACITY');r['samples']=[dict(activeJourneys=n,requestId=f'{n}-{i}',observedAt=r['observedAt'],
       technicalSuccess=True,acceptedMs=100,candidateVisibleMs=1000) for n in (1,4,8) for i in range(20)]
  r['queueWindows']=[dict(activeJourneys=n,startDepth=1,endDepth=0,oldestMs=100) for n in (1,4,8)]
  return r
 def test_summary_cannot_replace_measurements(self):
  for name in m.CASE_CONTRACTS:self.assertTrue(m.evaluate(name,self.report(name),self.bundle()))
 def test_version_and_simulation_fail(self):
  r=self.capacity();r['evidenceKind']='SIMULATION';self.assertTrue(m.evaluate('CAPACITY',r,self.bundle()))
  r=self.capacity();r['jarSha256']='c'*64;self.assertTrue(m.evaluate('CAPACITY',r,self.bundle()))
 def test_all_case_contracts_require_trace_and_observed_facts(self):
  for name in m.CASE_CONTRACTS:
   if name in ('MIGRATION_AND_RESTORE','HUMAN_STORE_ACCEPTANCE'):continue
   r=self.cases(name);self.assertFalse(m.evaluate(name,r,self.bundle()))
   r['cases'][0]['assertions'][0]['observed']=False;self.assertTrue(m.evaluate(name,r,self.bundle()))
   r=self.cases(name);r['cases'][0].pop('traceRef');self.assertTrue(m.evaluate(name,r,self.bundle()))
 def test_capacity_recomputes_p95_and_rejects_failed_request(self):
  r=self.capacity();self.assertFalse(m.evaluate('CAPACITY',r,self.bundle()))
  for key,value in [('candidateVisibleMs',16000),('acceptedMs',2100),('technicalSuccess',False)]:
   bad=copy.deepcopy(r)
   for row in bad['samples'][:3]:row[key]=value
   self.assertTrue(m.evaluate('CAPACITY',bad,self.bundle()))
 def test_capacity_sample_shortage_or_growing_queue_fails(self):
  r=self.capacity();r['samples'].pop();self.assertTrue(m.evaluate('CAPACITY',r,self.bundle()))
  r=self.capacity();r['queueWindows'][0]['endDepth']=2;self.assertTrue(m.evaluate('CAPACITY',r,self.bundle()))
 def test_restore_targets_are_measured(self):
  r=self.cases('MIGRATION_AND_RESTORE');r['measurements']=dict(rpoSeconds=60,rtoSeconds=180)
  self.assertFalse(m.evaluate('MIGRATION_AND_RESTORE',r,self.bundle()))
  r['measurements']['rtoSeconds']=1801;self.assertTrue(m.evaluate('MIGRATION_AND_RESTORE',r,self.bundle()))
 def test_human_acceptance_cannot_be_model_review(self):
  r=self.cases('HUMAN_STORE_ACCEPTANCE');self.assertTrue(m.evaluate('HUMAN_STORE_ACCEPTANCE',r,self.bundle()))
  for case in r['cases']:case.update(reviewSource='HUMAN',reviewer='unit-fixture-only')
  self.assertFalse(m.evaluate('HUMAN_STORE_ACCEPTANCE',r,self.bundle()))
 def test_enabled_provider_missing_cost_coverage_fails(self):
  r=self.report('COST_COVERAGE');r['capabilities']=[];r['budgetTests']={}
  self.assertTrue(m.evaluate('COST_COVERAGE',r,self.bundle()))
 def test_malformed_cases_fail_without_crashing(self):
  for value in (None,{},'wrong'):
   r=self.report('MEDIA_RETENTION');r['cases']=value
   self.assertTrue(m.evaluate('MEDIA_RETENTION',r,self.bundle()))
if __name__=='__main__':unittest.main()
