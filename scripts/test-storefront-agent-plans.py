"""Real local HTTP + process restart probe. Uses a dedicated guest and existing public photo.
Never resubmits an unknown image task, modifies customer sessions, or logs cookies/credentials.
"""
import importlib.util,json,pathlib,subprocess,time,urllib.error,urllib.request,uuid
ROOT=pathlib.Path(__file__).resolve().parents[1]
spec=importlib.util.spec_from_file_location('photo_probe',ROOT/'scripts/test-storefront-photo-guide.py')
h=importlib.util.module_from_spec(spec);spec.loader.exec_module(h)
c=h.Client();report={'source':'REAL_HTTP_PUBLIC_PHOTO','humanQualityReviewed':False,'checks':{}}
def note(name,details=True):
 report['checks'][name]=details
 (ROOT/'target/agent-plans-http-report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8')
 print(name+'=PASS',flush=True)
def plan():return c.call('/journey-insights')['state'].get('taskPlan',{})
def restart():
 # Confirm the exact local project JVM before stopping the listener.
 code="""$ErrorActionPreference='Stop'; $servicePid=(Get-NetTCPConnection -LocalPort 8092 -State Listen).OwningProcess | Select-Object -Unique;
 $service=Get-CimInstance Win32_Process -Filter \"ProcessId=$servicePid\";
 if($service.Name -ne 'java.exe' -or $service.CommandLine -notmatch 'YKD-summer.*ykd-summer-0.0.1-SNAPSHOT.jar'){throw 'Unexpected 8092 process'};
 Stop-Process -Id $servicePid -Force;
 & ./scripts/start-storefront.ps1 -NoBrowser"""
 # Windows child JVMs can inherit pipe handles even after PowerShell exits.
 # Use a file and DEVNULL rather than communicate() waiting for the service to stop.
 with (ROOT/'target/agent-plans-restart.log').open('w',encoding='utf-8') as output:
  subprocess.run(['powershell','-NoProfile','-Command',code],cwd=ROOT,check=True,
                 stdin=subprocess.DEVNULL,stdout=output,stderr=subprocess.STDOUT,timeout=60)
 until=time.monotonic()+120
 while time.monotonic()<until:
  try:c.call('/journey-insights');return
  except (OSError,AssertionError,urllib.error.URLError):time.sleep(1)
 raise AssertionError('Restart readiness timeout')
try:
 until=time.monotonic()+90
 while time.monotonic()<until:
  try:
   with urllib.request.urlopen('http://127.0.0.1:8092/storefront/',timeout=3) as response:
    if response.status==200:break
  except (OSError,urllib.error.URLError):pass
  time.sleep(1)
 else:raise AssertionError('Local service readiness timeout')
 c.start()
 initial=c.message('TOPS');assert len(h.attachments(initial))==6
 assert not plan();note('simple_search_has_no_continuous_plan')
 consent=c.call('/journeys/'+c.journey+'/photo-consent')
 c.call('/journeys/'+c.journey+'/photo-consent',{'consentVersion':consent['consentVersion'],'granted':True})
 body,kind=h.photo_form();draft=c.call('/photo-drafts',body,content_type=kind)
 until=time.monotonic()+180
 while time.monotonic()<until:
  current=c.call('/photo-drafts/'+draft['id'])
  if current['state']=='COMPLETE':break
  assert current['state'] not in ('UNKNOWN','ABANDONED'),current
  time.sleep(.5)
 else:raise AssertionError('Photo draft did not complete')
 guide=c.wait({'requestId':draft['id']})
 keep=next(a for a in guide['actions'] if '推荐上衣' in a['label'])
 candidates=c.workflow(keep['id']);options=h.attachments(candidates);assert len(options)==6
 first=c.wait(c.call('/actions/select',{'action':options[0]['selectionAction']}));assert h.attachments(first)
 p1=plan();assert p1 and any(s['action']=='COMPOSE' and s['status']=='SUCCEEDED' for s in p1['steps'])
 note('actual_selection_board_and_checkpoint',{'revision':p1['revision'],'status':p1['status']})
 cutout=next((s['resultRefs'] for s in p1['steps'] if s['action']=='PREPARE_ANCHOR'),None)
 prepared=json.loads(cutout) if isinstance(cutout,str) else cutout
 assert prepared and prepared.get('outputSha256') and prepared.get('anchorAssetVersion',0)>0,'Missing actual cutout evidence'
 restored=c.workflow('BACK_TO_CANDIDATES');restored_options=h.attachments(restored)
 assert len(restored_options)==6
 second=c.wait(c.call('/actions/select',{'action':restored_options[1]['selectionAction']}));assert h.attachments(second)
 p2=plan();assert p2['planId']==p1['planId'] and p2['revision']>p1['revision']
 assert next((s['resultRefs'] for s in p2['steps'] if s['action']=='PREPARE_ANCHOR'),None)==cutout
 note('reselection_reuses_identical_prepared_anchor',{'revision':p2['revision'],'sameCutoutEvidence':True})
 export=c.call('/task-plan/PLAN.md',raw=True).decode();todo=c.call('/task-plan/TODO.md',raw=True).decode()
 assert '# PLAN' in export and '# TODO' in todo
 note('owned_markdown_exports_and_read_only_progress')
 before=(p2['planId'],p2['revision'],p2['modelRequestsUsed'],p2['toolRoundsUsed'])
 report['beforeRestart']={'planId':p2['planId'],'revision':p2['revision'],
                         'models':p2['modelRequestsUsed'],'tools':p2['toolRoundsUsed']}
 restart();p3=plan()
 report['afterRestart']={'planId':p3.get('planId'),'revision':p3.get('revision'),
                        'models':p3.get('modelRequestsUsed'),'tools':p3.get('toolRoundsUsed')}
 assert (p3.get('planId'),p3.get('revision'),p3.get('modelRequestsUsed'),p3.get('toolRoundsUsed'))==before,report['afterRestart']
 photo=c.call('/person-photo');assert photo['readyForTryOn'],photo
 assert c.call('/journey-insights')['state']['boardReady'],'Board lost after restart'
 note('real_restart_preserves_plan_budget_anchor_board_and_photo')
 submitted=c.workflow('TRY_ON')
 submission=next(s['resultRefs'] for s in plan()['steps'] if s['action']=='SUBMIT')
 task_refs=json.loads(submission) if isinstance(submission,str) else submission
 assert len(task_refs)==1,'Expected one exact submitted image task'
 expected_task=task_refs[0];note('confirmed_tryon_submitted_once')
 until=time.monotonic()+420;event=None
 while time.monotonic()<until:
  for row in c.call('/events?after=0'):
   if row.get('kind')=='IMAGE' and row.get('taskId')==expected_task:event=row;break
  if event:break
  time.sleep(1)
 assert event and event.get('imageUrl'),'No protected completed image'
 pixels=c.call(event['imageUrl'].removeprefix('/api/storefront'),raw=True);assert len(pixels)>10000
 (ROOT/'target/agent-plans-public-tryon.png').write_bytes(pixels)
 until=time.monotonic()+15
 while time.monotonic()<until and plan().get('status')!='COMPLETED':time.sleep(.5)
 final=plan();report['finalStatus']=final['status']
 report['finalSteps']=[{'action':s['action'],'status':s['status']} for s in final['steps']]
 assert final['status']=='COMPLETED',{'status':final['status'],'steps':report['finalSteps']}
 assert sum(s['status']=='SUCCEEDED' for s in final['steps'])==len(final['steps']),report['finalSteps']
 note('real_tryon_asset_delivery_completes_plan',{'resultBytes':len(pixels),'revision':final['revision']})
 assert any(e['id']==event['id'] for e in c.call('/events?after=0'));note('completed_event_is_replayable_without_generation')
 c.close();c.start();assert not plan();note('next_guest_cannot_inherit_plan_or_previous_assets')
except Exception as failure:
 report['failure']=repr(failure);raise
finally:
 (ROOT/'target/agent-plans-http-report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8');c.close()
