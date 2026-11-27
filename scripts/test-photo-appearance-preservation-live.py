"""Isolated HTTP acceptance: deliberately confirm the wrong color without recoloring photographed clothes."""
import argparse,base64,importlib.util,json,pathlib,time,uuid
ROOT=pathlib.Path(__file__).resolve().parents[1]
p=argparse.ArgumentParser(description=__doc__);p.add_argument('--fixture',type=pathlib.Path,required=True);p.add_argument('--out',type=pathlib.Path,required=True);a=p.parse_args();a.out.mkdir(parents=True,exist_ok=True)
s=importlib.util.spec_from_file_location('m',ROOT/'scripts/test-search-contract-live-matrix.py');m=importlib.util.module_from_spec(s);s.loader.exec_module(m)
report={'usesCustomerSession':False,'checks':{},'steps':[]};pending=None

class UnknownImageResult(RuntimeError):pass

def save():(a.out/'report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2,default=str),encoding='utf-8')
def body(v):return v.get('reply') or v
def imgs(v):return body(v).get('attachments') or []
def text(v):return body(v).get('text') or v.get('message','')
def note(k,v=True):report['checks'][k]=v;save();print(k+'=PASS',flush=True)
def record(r,v):report['steps'].append({'request':r,'text':text(v),'images':len(imgs(v))});save();return r,v
def req(c,path,payload):
 r=str(uuid.uuid4());return record(r,c.wait(c.call(path,payload,request_id=r)))
def workflow(c,action,source):
 prepared=c.call('/actions/prepare',{'actionId':action,'sourceRequestId':source});assert not prepared['confirmationRequired'],prepared
 return req(c,'/actions/workflow',{'actionId':action,'sourceRequestId':source,'contextToken':prepared['contextToken'],'confirmHistorical':False})
def await_result(c,r):
 end=time.monotonic()+600
 while time.monotonic()<end:
  for e in c.call('/events'):
   if e.get('sourceRequestId')!=r:continue
   if e['kind']=='IMAGE':
    (a.out/'tryon.png').write_bytes(c.call(e['imageUrl'].replace('/api/storefront',''),raw=True));return e
   assert '图片任务未完成' not in e.get('text',''),e.get('text')
  # UNKNOWN is a known unresolved supplier outcome. Do not wait another ten
  # minutes in finally or resubmit an already accepted paid task.
  with m.fixtures.database_module.database() as db,db.cursor() as cur:
   cur.execute('SELECT task_id,status FROM agent_plan_receipts WHERE request_id=%s AND scoped_user_id=(SELECT scoped_user_id FROM storefront_journeys WHERE id=%s)',(r,c.journey));receipts=cur.fetchall()
  if any(row['status']=='UNKNOWN' for row in receipts):
   report['unknownReceipts']=receipts;save();raise UnknownImageResult('原图片任务结果UNKNOWN；需查原单，未重复提交')
  time.sleep(2)
 raise AssertionError('Paid try-on result not delivered')
with m.fixtures.test_device() as token:
 c=m.h.Client(token)
 try:
  c.start(member=True);report['journey']=c.journey;save()
  consent=c.call('/journeys/'+c.journey+'/photo-consent');c.call('/journeys/'+c.journey+'/photo-consent',{'consentVersion':consent['consentVersion'],'granted':True})
  r,v,_=m.send(c,image=a.fixture,purpose='REPLACE_PERSON');record(r,v)
  r,v=req(c,'/messages/from-current-photo',{'photoId':c.call('/person-photo')['photoId']})
  for _ in range(8):
   views=c.call('/photo-recognition/current');view=next((x for x in views if any(g['category']=='BOTTOM' for g in x['result']['garments']) and x['status'] in {'READY','NEEDS_CONFIRMATION'}),None)
   if view:break
   direction=next((x for x in views if x['status']=='NEEDS_DIRECTION'),None)
   if direction:r,v=req(c,'/photo-recognition/retry',{'id':direction['id'],'revision':str(direction['revision']),'sourceCategory':'BOTTOM'});continue
   time.sleep(2)
  else:raise AssertionError('No original pants recognition available')
  bottom=next(g for g in view['result']['garments'] if g['category']=='BOTTOM');report['originalVisionColor']=bottom.get('evidence',{}).get('visionColor');assert report['originalVisionColor']!='WHITE'
  confirmed=c.call('/photo-recognition/confirm',{'id':view['id'],'revision':view['revision'],'requestId':str(uuid.uuid4()),'garmentId':bottom['anchorId'],'mode':'CONFIRM_FIELDS','color':'WHITE','category':'BOTTOM','fit':None,'pattern':None,'polygon':[]})
  assert next(g for g in confirmed['result']['garments'] if g['anchorId']==bottom['anchorId'])['color']=='WHITE';note('wrong_color_is_only_a_semantic_confirmation')
  r,v=req(c,'/photo-recognition/continue',{'id':confirmed['id'],'revision':str(confirmed['revision'])})
  choices=[x for x in imgs(v) if x.get('selectionAction')];assert choices,text(v);note('matching_still_returns_companion_candidates',len(choices))
  selection,reply=req(c,'/actions/select',{'action':choices[0]['selectionAction']})
  end=time.monotonic()+260
  while time.monotonic()<end:
   state=c.call('/actions/board-state')
   if state.get('state')=='COMPLETE':
    b=c.wait(state)
    if imgs(b):bid=state['requestId'];record(bid,b);break
   time.sleep(1)
  else:raise AssertionError('Verified board not completed')
  image=imgs(b)[0];location=image.get('dataUrl') or image.get('url') or image.get('imageUrl')
  try:
   assert isinstance(location,str) and location
   if location.startswith('data:'):preview=base64.b64decode(location.split(',',1)[1])
   else:
    assert location.startswith('/api/storefront/'), 'Unexpected preview transport'
    preview=c.call(location.replace('/api/storefront','',1),raw=True)
   (a.out/'board.png').write_bytes(preview)
  except Exception as error:report['previewDownloadError']=str(error)[:300];save()

  with m.fixtures.database_module.database() as db,db.cursor() as cur:
   cur.execute("SELECT payload_json FROM image_channel_jobs WHERE JSON_UNQUOTE(JSON_EXTRACT(payload_json,'$.journey'))=%s",(c.journey,));jobs=[json.loads(x['payload_json']) for x in cur.fetchall()]
   cutouts=[j for j in jobs if j.get('prompt','').startswith('Create a clean standalone product image')];assert cutouts
   for j in cutouts:assert 'color: WHITE' not in j['prompt'] and '用户已确认' not in j['prompt'],j['prompt']
   cur.execute("SELECT snapshot_json FROM fashion_recommendation_decisions WHERE journey_id=%s AND decision_kind='CUTOUT_APPEARANCE_REVIEW' ORDER BY created_at",(c.journey,));audits=[json.loads(x['snapshot_json']) for x in cur.fetchall()];assert any(x.get('details',x).get('passed') for x in audits),audits
   (a.out/'cutout-audits.json').write_text(json.dumps(audits,ensure_ascii=False,indent=2),encoding='utf-8')
  note('generator_never_receives_confirmed_white');note('board_requires_original_photo_appearance_review')
  pending,v=workflow(c,'TRY_ON',bid);report['tryonRequest']=pending;save();event=await_result(c,pending);pending=None
  with m.fixtures.database_module.database() as db,db.cursor() as cur:
   cur.execute("SELECT payload_json FROM image_channel_jobs WHERE JSON_UNQUOTE(JSON_EXTRACT(payload_json,'$.journey'))=%s",(c.journey,));jobs=[json.loads(x['payload_json']) for x in cur.fetchall()]
   fitting=[j for j in jobs if (j.get('references') or {}).get('tryOnContract',{}).get('originalAppearances')];assert fitting
   assert any('原照片外观一致' in j.get('review','') for j in fitting),fitting[-1].get('review')
   assert any('Retain the original photographed garment layers [BOTTOM]' in j.get('prompt','') for j in fitting)
   report['finalReview']=[j.get('review') for j in fitting];save()
  note('final_tryon_also_passes_original_photo_review');note('original_pants_are_retained_when_replacing_only_top')
 except UnknownImageResult as error:
  report['status']='PARTIAL';report['pendingOutcome']=str(error);pending=None;save()
 finally:
  if pending:
   try:await_result(c,pending)
   except Exception as error:report['pendingOutcome']=str(error)[:300];save()
  c.close();save()
