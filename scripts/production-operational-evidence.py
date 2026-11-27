"""Validate version-bound raw operation measurements. A summary's PASSED field is never sufficient."""
import datetime, math, statistics

CASE_CONTRACTS = {
 'DEPLOYMENT_TLS': {'https','secure_cookie','csrf','camera_permission','upload_limit','management_not_public'},
 'PHOTO_CONSENT_AND_ISOLATION': {'consent_required','owner_asset_denied','logout_late_result','next_guest_isolated','member_scope'},
 'MEDIA_RETENTION': {'expired_original_removed','expired_derivative_removed','referenced_asset_preserved','failed_delete_retried'},
 'SUPPLIER_UNKNOWN_RECOVERY': {'before_dispatch_crash','after_submit_crash','before_publish_crash','late_old_result','duplicate_callback','unknown_reconciled'},
 'MIGRATION_AND_RESTORE': {'cold_migration','upgrade_copy','backup_restore','asset_versions','vector_rebuild','application_rollback'},
 'ALERT_DELIVERY': {'dependency_down','queue_age','unknown_growth','cleanup_failure','budget_breach','delivery_and_recovery'},
 'JOURNEYS_J01_J12': {f'J{i:02}' for i in range(1,13)},
 'HUMAN_STORE_ACCEPTANCE': {'device_operation','recommendation','collage','single_tryon','outfit_tryon','guidance','exit_isolation'},
}
CAPABILITIES={'CHAT','VISION','EMBEDDING','RESPONSES','IMAGE_GENERATION','IMAGE_EDIT','ASR','TTS','GUIDE','EXPERT'}

def finite(value):
 return isinstance(value,(int,float)) and not isinstance(value,bool) and math.isfinite(value) and value>=0

def timestamp(value):
 try:
  t=datetime.datetime.fromisoformat(value.replace('Z','+00:00'))
  return t if t.tzinfo is not None else None
 except (ValueError,TypeError,AttributeError):return None

def p95(values):
 return sorted(values)[math.ceil(len(values)*.95)-1]

def evaluate(name, report, bundle):
 errors=[]
 if not isinstance(report,dict):return ['Raw report must be an object']
 if (report.get('schema')!='single-store-operation-evidence-v1' or report.get('check')!=name
     or report.get('jarSha256')!=bundle.get('jarSha256') or report.get('catalogSha256')!=bundle.get('catalogSha256')
     or not timestamp(report.get('observedAt')) or not report.get('operator')
     or report.get('evidenceKind') not in {'REAL_HTTP','REAL_INFRA','HUMAN'}):
  errors.append('Raw report identity, timestamp or version does not match')
 if name in CASE_CONTRACTS:
  rows=report.get('cases',[]);seen=set()
  if not isinstance(rows,list):return errors+['Raw cases required']
  for r in rows:
   if not isinstance(r,dict):errors.append('Invalid raw case');continue
   key=r.get('id')
   if key not in CASE_CONTRACTS[name] or key in seen:errors.append('Unknown or duplicate raw case');continue
   seen.add(key)
   # Assertions contain observed and expected facts; screenshot/log references are independently hashed.
   assertions=r.get('assertions',[])
   if (not r.get('traceRef') or not timestamp(r.get('observedAt')) or not isinstance(assertions,list) or not assertions
       or any(not isinstance(a,dict) or not a.get('name') or 'observed' not in a or 'expected' not in a
           or a['observed']!=a['expected'] for a in assertions)):
    errors.append(str(key)+': observed assertions and trace required')
   if name=='HUMAN_STORE_ACCEPTANCE' and (r.get('reviewSource')!='HUMAN' or not r.get('reviewer')):
    errors.append(str(key)+': human reviewer required')
  if seen!=CASE_CONTRACTS[name]:errors.append('Incomplete raw scenario coverage')
  if name=='MIGRATION_AND_RESTORE':
   measurements=report.get('measurements',{})
   for field,ceiling in [('rpoSeconds',3600),('rtoSeconds',1800)]:
    if not finite(measurements.get(field)) or measurements[field]>ceiling:errors.append(field+': restore target exceeded or missing')
 if name=='CAPACITY':
  rows=report.get('samples',[])
  if not isinstance(rows,list):return errors+['Raw capacity samples required']
  for load in (1,4,8):
   level=[r for r in rows if isinstance(r,dict) and r.get('activeJourneys')==load]
   if len(level)<20:errors.append(f'load {load}: at least 20 measured operations required');continue
   for r in level:
    if (not r.get('requestId') or not timestamp(r.get('observedAt')) or r.get('technicalSuccess') is not True
        or not finite(r.get('acceptedMs')) or not finite(r.get('candidateVisibleMs'))):errors.append(f'load {load}: failed or incomplete operation')
   accepted=[r['acceptedMs'] for r in level if finite(r.get('acceptedMs'))]
   candidates=[r['candidateVisibleMs'] for r in level if finite(r.get('candidateVisibleMs'))]
   if not accepted or p95(accepted)>2000:errors.append(f'load {load}: acceptance P95 exceeded')
   if not candidates or p95(candidates)>15000:errors.append(f'load {load}: candidate P95 exceeded')
   windows=report.get('queueWindows',[])
   windows=[w for w in windows if isinstance(w,dict) and w.get('activeJourneys')==load] if isinstance(windows,list) else []
   if not windows or any(not finite(w.get('startDepth')) or not finite(w.get('endDepth')) or w['endDepth']>w['startDepth']
                       or not finite(w.get('oldestMs')) or w['oldestMs']>15000 for w in windows):errors.append(f'load {load}: queue stability not proved')
 if name=='COST_COVERAGE':
  enabled=bundle.get('enabledPaidCapabilities',[])
  coverage=report.get('capabilities',[])
  if not isinstance(enabled,list) or not enabled or set(enabled)-CAPABILITIES:errors.append('Frozen enabled capability inventory required')
  if not isinstance(coverage,list):coverage=[];errors.append('Capability coverage required')
  seen=set()
  for row in coverage:
   if not isinstance(row,dict):errors.append('Invalid cost coverage row');continue
   kind=row.get('capability')
   if kind not in enabled or kind in seen:errors.append('Duplicate or unexpected capability');continue
   seen.add(kind)
   if not row.get('adapter') or not row.get('pricingSource') or not row.get('providerReceiptRef'):
    errors.append(str(kind)+': adapter, pricing and real receipt required')
   if row.get('pricingMode')!='VERIFIED':errors.append(str(kind)+': simulated or unspecified prices cannot prove real cost coverage')
   cases=row.get('cases',{})
   expected={'reserveBeforeDispatch':True,'receiptSettledOnce':True,'unknownHoldsAmount':True,'restartRestoresBudget':True,'missingScopeDenied':True,'unpricedModelDenied':True}
   if not isinstance(cases,dict) or any(cases.get(k) is not v for k,v in expected.items()):errors.append(str(kind)+': accounting contract not proved')
  if seen!=set(enabled):errors.append('Not all enabled paid capabilities covered')
  tests=report.get('budgetTests',{})
  if not isinstance(tests,dict) or any(tests.get(k) is not True for k in ('globalAcrossOwners','dailyLimit','operationLimit','journeyLimit','unknownNotFree','breachSuspends')):
   errors.append('Four-level budgets and UNKNOWN/breach evidence required')
 return errors
