"""Fail-closed release gate. Recomputes human quality and four-arm benefit from hashed raw evidence.
This command never deploys, enables experts, calls providers, or edits customer data.
"""
import argparse, datetime, hashlib, importlib.util, json, pathlib, zipfile
ROOT=pathlib.Path(__file__).resolve().parents[1]
REQUIRED_CHECKS={'DEPLOYMENT_TLS','PHOTO_CONSENT_AND_ISOLATION','MEDIA_RETENTION','SUPPLIER_UNKNOWN_RECOVERY','MIGRATION_AND_RESTORE','CAPACITY','COST_COVERAGE','ALERT_DELIVERY','JOURNEYS_J01_J12','HUMAN_STORE_ACCEPTANCE'}
RAW={'catalog','gold','modeRuns','developmentRuns','experimentManifest','triggerRuns','operationalChecks','runtimeJar','sourceManifest','sourceArchive'}

def module(name,file):
 spec=importlib.util.spec_from_file_location(name,ROOT/'scripts'/file);m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m);return m
multi=module('release_modes','compare-agent-execution-modes.py');quality=module('release_quality','catalog-quality-gate.py')
operations=module('release_operations','production-operational-evidence.py')

def evaluate(bundle,root):
 errors=[];artifacts={};root=root.resolve();policy=multi.POLICY['version']
 stage=bundle.get('stage','RELEASE')
 if stage not in {'ENGINEERING','RELEASE'}:errors.append('Unknown release stage')
 required_checks=REQUIRED_CHECKS-{'HUMAN_STORE_ACCEPTANCE'} if stage=='ENGINEERING' else REQUIRED_CHECKS
 if bundle.get('schema')!='single-store-release-v2' or bundle.get('policyVersion')!=policy:errors.append('Release/policy schema mismatch')
 for key in ('jarSha256','sourceManifestSha256','catalogSha256'):
  value=bundle.get(key,'')
  if not isinstance(value,str) or len(value)!=64 or any(c not in '0123456789abcdef' for c in value):errors.append('Missing version hash: '+key)
 entries=bundle.get('artifacts',{})
 if not isinstance(entries,dict):entries={};errors.append('Invalid artifact manifest')
 if not RAW.issubset(entries):errors.append('Missing raw quality, experiment or operations evidence')
 for name,item in entries.items():
  try:
   path=(root/item['path']).resolve()
   if not path.is_relative_to(root) or not path.is_file():raise ValueError('Path must stay inside evidence bundle')
   data=path.read_bytes()
   if hashlib.sha256(data).hexdigest()!=item['sha256']:raise ValueError('Evidence digest mismatch')
   artifacts[name]=json.loads(data) if item.get('format','json')=='json' else {'format':'binary','sha256':item['sha256'],'path':str(path)}
   if name=='catalog' and item['sha256']!=bundle.get('catalogSha256'):raise ValueError('Catalog version mismatch')
  except (KeyError,TypeError,ValueError,OSError):errors.append('Invalid or changed artifact: '+name)
 try:
  if artifacts['runtimeJar']['sha256']!=bundle.get('jarSha256'):raise ValueError('Runtime hash does not match binary')
  if entries['sourceManifest']['sha256']!=bundle.get('sourceManifestSha256'):raise ValueError('Source manifest hash mismatch')
  with zipfile.ZipFile(artifacts['runtimeJar']['path']) as jar:
   if not any(n.startswith('BOOT-INF/classes/') for n in jar.namelist()):raise ValueError('Not an executable application')
  with zipfile.ZipFile(artifacts['sourceArchive']['path']) as archive:
   manifest=artifacts['sourceManifest'].get('sourceFiles',[])
   if not manifest or len({r['path'] for r in manifest})!=len(manifest):raise ValueError('Invalid source manifest')
   if set(archive.namelist())!={r['path'] for r in manifest}:raise ValueError('Archive/manifest file coverage mismatch')
   for row in manifest:
    if hashlib.sha256(archive.read(row['path'])).hexdigest()!=row['sha256']:raise ValueError('Changed source')
 except (KeyError,TypeError,ValueError,OSError,zipfile.BadZipFile):errors.append('Actual runtime binary and complete source archive required')
 quality_report=None;mode_report=None
 if {'catalog','gold'}.issubset(artifacts):
  try:quality_report=quality.evaluate(artifacts['catalog'],artifacts['gold'])
  except (KeyError,TypeError,ValueError):errors.append('Invalid catalog review structure')
  if not quality_report or quality_report['decision']!='CATALOG_QUALITY_PASSED':errors.append('Human catalog quality not passed')
 if {'modeRuns','experimentManifest','triggerRuns'}.issubset(artifacts):
  try:
   manifest=artifacts['experimentManifest']
   if manifest.get('catalogHash')!=bundle.get('catalogSha256'):errors.append('Experiment catalog differs from release catalog')
   mode_report=multi.compare(artifacts['modeRuns'],manifest,artifacts['triggerRuns'],artifacts.get('developmentRuns'))
  except (KeyError,TypeError,ValueError):errors.append('Invalid experiment evidence structure')
  if not mode_report or mode_report['decision']!='ELIGIBLE_FOR_ISOLATED_CANARY':errors.append('Four-arm multi-Agent benefit not admitted')
 checks=artifacts.get('operationalChecks',[]);seen=set()
 if not isinstance(checks,list):checks=[];errors.append('Operational checks must be a list')
 for check in checks:
  if not isinstance(check,dict):errors.append('Invalid operational check');continue
  key=check.get('name')
  if key not in required_checks or key in seen:errors.append('Unknown/duplicate operational check');continue
  seen.add(key)
  evidence=check.get('evidenceArtifacts',[])
  if (check.get('status')!='PASSED' or check.get('evidenceKind') not in {'REAL_HTTP','REAL_INFRA','HUMAN'}
      or check.get('jarSha256')!=bundle.get('jarSha256') or check.get('catalogSha256')!=bundle.get('catalogSha256')
      or not operations.timestamp(check.get('observedAt')) or not check.get('operator') or not evidence or not isinstance(evidence,list)
      or any(x not in artifacts or x in RAW for x in evidence)):
   errors.append(str(key)+': real, version-bound evidence required')
  else:
   matching=[artifacts[x] for x in evidence if isinstance(artifacts[x],dict) and artifacts[x].get('check')==key]
   if len(matching)!=1:errors.append(str(key)+': exactly one raw measurement report required')
   else:
    errors.extend(str(key)+': '+e for e in operations.evaluate(key,matching[0],bundle))
    report=matching[0]
    cases=report.get('cases',[])
    for case in cases if isinstance(cases,list) else []:
     if isinstance(case,dict) and (case.get('traceRef') not in artifacts or case.get('traceRef') in evidence or case.get('traceRef') in RAW):
      errors.append(str(key)+': separate hashed case trace required')
    if key=='COST_COVERAGE':
     coverage=report.get('capabilities',[])
     for row in coverage if isinstance(coverage,list) else []:
      if not isinstance(row,dict):continue
      for field in ('providerReceiptRef','pricingEvidenceRef'):
       ref=row.get(field)
       if ref not in artifacts or ref in RAW or ref in evidence:
        errors.append(str(key)+': separate hashed '+field+' required')
 if seen!=required_checks:errors.append('Missing operational checks: '+','.join(sorted(required_checks-seen)))
 return {'schema':'single-store-release-result-v2','policyVersion':policy,'stage':stage,'decision':('ENGINEERING_READY_FOR_HUMAN' if stage=='ENGINEERING' else 'READY_FOR_RELEASE') if not errors else 'BLOCKED',
         'errors':errors,'catalogQuality':quality_report,'multiAgentBenefit':mode_report,
         'verifiedArtifacts':sorted(artifacts),'jarSha256':bundle.get('jarSha256'),'catalogSha256':bundle.get('catalogSha256'),
         'evaluatedAt':datetime.datetime.now(datetime.timezone.utc).isoformat()}

if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('--bundle',type=pathlib.Path,required=True);p.add_argument('--out',type=pathlib.Path,default=pathlib.Path('target/production-release-result.json'));p.add_argument('--require-release',action='store_true');a=p.parse_args()
 try:result=evaluate(json.loads(a.bundle.read_text(encoding='utf-8')),a.bundle.parent)
 except (OSError,ValueError,TypeError):result={'decision':'BLOCKED','errors':['Missing or invalid release bundle']}
 if a.require_release and result.get('stage')!='RELEASE':
  result['decision']='BLOCKED';result.setdefault('errors',[]).append('Formal release requires RELEASE stage and onsite human acceptance')
 a.out.parent.mkdir(parents=True,exist_ok=True);a.out.write_text(json.dumps(result,ensure_ascii=False,indent=2),encoding='utf-8')
 print(result['decision']);raise SystemExit(0 if result['decision'] in {'ENGINEERING_READY_FOR_HUMAN','READY_FOR_RELEASE'} else 2)
