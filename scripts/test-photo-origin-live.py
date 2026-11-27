"""Real MY_CLOTHES upload and direction/confirmation buttons, in an isolated account."""
import argparse,importlib.util,json,pathlib,time,uuid,urllib.request
ROOT=pathlib.Path(__file__).resolve().parents[1]
p=argparse.ArgumentParser();p.add_argument('--role',choices=['TOP','BOTTOM'],required=True);p.add_argument('--out',type=pathlib.Path,required=True);p.add_argument('--fixture',type=pathlib.Path,required=True);a=p.parse_args();a.out.mkdir(parents=True,exist_ok=True)
s=importlib.util.spec_from_file_location('m',ROOT/'scripts/test-search-contract-live-matrix.py');m=importlib.util.module_from_spec(s);s.loader.exec_module(m)
report={'usesCustomerSession':False,'role':a.role,'checks':{},'steps':[]}
def save():(a.out/'report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2,default=str),encoding='utf-8')
def body(v):return v.get('reply') or v
def images(v):return body(v).get('attachments') or []
def check(k,v=True):assert v,k;report['checks'][k]=True;save();print(k+'=PASS',flush=True)
def req(c,path,data):
 r=str(uuid.uuid4());v=c.wait(c.call(path,data,request_id=r));report['steps'].append({'request':r,'path':path,'text':body(v).get('text'),'images':len(images(v))});save();return r,v
deadline=time.monotonic()+40
while True:
 try:
  with urllib.request.urlopen('http://127.0.0.1:8092/actuator/health',timeout=3) as v:assert json.load(v)['status']=='UP'
  break
 except Exception:
  if time.monotonic()>deadline:raise
  time.sleep(1)
with m.fixtures.test_device() as token:
 c=m.h.Client(token)
 try:
  c.start(member=True);report['journey']=c.journey;consent=c.call('/journeys/'+c.journey+'/photo-consent');c.call('/journeys/'+c.journey+'/photo-consent',{'consentVersion':consent['consentVersion'],'granted':True})
  r,v,_=m.send(c,scenario='MY_CLOTHES',image=a.fixture);report['steps'].append({'request':r,'path':'/messages MY_CLOTHES','text':body(v).get('text'),'images':len(images(v))});save();check('uploaded_through_actual_my_clothes_entry')
  continued=set()
  for _ in range(8):
   if images(v):break
   actions=body(v).get('actions') or v.get('actions') or v.get('nextActions') or []
   wanted='保留上装' if a.role=='TOP' else '保留下装'
   chosen=next((x for x in actions if x['id'].startswith('OWN_MATCH|') and wanted in x['label']),None)
   if chosen:r,v=req(c,'/actions/workflow',{'actionId':chosen['id'],'sourceRequestId':r});continue
   views=c.call('/photo-recognition/current');pending=next((x for x in views if x['status']=='NEEDS_DIRECTION'),None)
   if pending:r,v=req(c,'/photo-recognition/retry',{'id':pending['id'],'revision':str(pending['revision']),'sourceCategory':a.role});report['directionButtonUsed']=True;continue
   pending=next((x for x in views if x['status']=='NEEDS_CONFIRMATION'),None)
   if pending:
    choices=[g for g in pending['result']['garments'] if g.get('evidence',{}).get('confirmationFields')];assert choices,pending['status'];g=next((g for g in choices if g['category']==a.role),choices[0]);fields=g['evidence']['confirmationFields'];assert set(fields)<={'COLOR','CATEGORY'},fields
    confirmed=c.call('/photo-recognition/confirm',{'id':pending['id'],'revision':pending['revision'],'requestId':str(uuid.uuid4()),'garmentId':g['anchorId'],'mode':'CONFIRM_FIELDS','color':('BLUE' if g['category']=='TOP' else 'WHITE') if 'COLOR' in fields else None,'category':g['category'] if 'CATEGORY' in fields else None,'fit':None,'pattern':None,'polygon':[]})
    r,v=req(c,'/photo-recognition/continue',{'id':confirmed['id'],'revision':str(confirmed['revision'])});continue
   ready=next((x for x in views if x['status']=='READY'),None)
   if ready:
    identity=(ready['id'],ready['revision']);assert identity not in continued,'Ready photo repeated without delivering candidates';continued.add(identity)
    r,v=req(c,'/photo-recognition/continue',{'id':ready['id'],'revision':str(ready['revision'])});continue
   raise AssertionError('No usable direction/confirmation: '+body(v).get('text',''))
  assert images(v),'No companion candidates: '+body(v).get('text','');events=m.audit(c,r);(a.out/'events.json').write_text(json.dumps(events,ensure_ascii=False,indent=2,default=str),encoding='utf-8')
  bound=[x['details'] for x in events if x['kind']=='TASK_BOUND'];assert bound,events[-4:];fixed=bound[-1]['preserved'];check('correct_original_role_is_retained',len(fixed)==1 and fixed[0]['role']==a.role and fixed[0]['scope']=='TEMPORARY_UPLOAD')
  with m.fixtures.database_module.database() as db,db.cursor() as cur:
   cur.execute("SELECT JSON_EXTRACT(progress_json,'$.internalGarmentTask') task FROM storefront_web_request WHERE journey_id=%s AND request_id=%s",(c.journey,r));saved=cur.fetchone();task=json.loads(saved['task'])
  check('backend_binds_own_photo_source',task['conditions']['preserved'][0]['origin']=='OWN_PHOTO' and task['preserved'][0]['role']==a.role)
  check('source_mismatch_no_longer_rejected',not any(x['kind'] in {'PLAN_REJECTED','MESSAGE_EXECUTION_FAILED','DELIVERY_REJECTED'} for x in events));check('real_companion_candidates_returned',len(images(v))>0)
  r,v=req(c,'/actions/select',{'action':images(v)[0]['selectionAction']});check('candidate_selection_succeeds',not body(v).get('code'))
  until=time.monotonic()+180
  while time.monotonic()<until:
   board=c.call('/actions/board-state')
   if board.get('state')=='COMPLETE':v=c.wait(board);break
   if board.get('state') in {'FAILED','UNAVAILABLE'}:raise AssertionError('Board unavailable: '+str(board))
   time.sleep(2)
  check('selection_produces_real_outfit_board',bool(images(v)))
  import base64
  board_image=images(v)[0];url=board_image.get('dataUrl') or board_image.get('url') or board_image.get('imageUrl');assert url
  preview=base64.b64decode(url.split(',',1)[1]) if url.startswith('data:') else c.call(url.replace('/api/storefront','',1),raw=True)
  (a.out/'board.png').write_bytes(preview)
  extraction_events=[e for step in report['steps'] for e in m.audit(c,step['request']) if e['kind']=='CUTOUT_APPEARANCE_REVIEW']
  check('cutout_uses_output_role_audit_v2',any(e['details'].get('passed') and e['details'].get('policyVersion')=='original-garment-extraction-v2' for e in extraction_events))
  check('completed')
 except BaseException as e:report['error']=str(e);save();raise
 finally:
  try:c.end()
  except Exception:pass
