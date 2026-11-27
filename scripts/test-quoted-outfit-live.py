"""Real quoted catalog/board/try-on continuation on an isolated account and public full-clothing fixture."""
import argparse, importlib.util, json, pathlib, time, uuid
ROOT=pathlib.Path(__file__).resolve().parents[1]
p=argparse.ArgumentParser(description=__doc__);p.add_argument('--fixture',type=pathlib.Path,required=True);p.add_argument('--out',type=pathlib.Path,required=True);p.add_argument('--known-top-color',required=True);p.add_argument('--catalog-first',action='store_true');a=p.parse_args();a.out.mkdir(parents=True,exist_ok=True)
s=importlib.util.spec_from_file_location('m',ROOT/'scripts/test-search-contract-live-matrix.py');m=importlib.util.module_from_spec(s);s.loader.exec_module(m)
report={'checks':{},'steps':[],'usesCustomerSession':False};pending={}
def save():(a.out/'report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2,default=str),encoding='utf-8')
def body(v):return v.get('reply') or v
def text(v):return body(v).get('text') or v.get('message','')
def images(v):return body(v).get('attachments') or []
def actions(v):return v.get('actions') or v.get('nextActions') or body(v).get('actions') or []
def note(name,value=True):report['checks'][name]=value;save();print(name+'=PASS',flush=True)
def step(r,v):report['steps'].append({'request':r,'text':text(v),'images':len(images(v)),'actions':actions(v)});save()
def req(c,path,payload):
 r=str(uuid.uuid4());v=c.wait(c.call(path,payload,request_id=r));step(r,v);return r,v
def send(c,**kwargs):r,v,_=m.send(c,**kwargs);step(r,v);return r,v
def workflow(c,action,source):
 preview=c.call('/actions/prepare',{'actionId':action,'sourceRequestId':source});assert not preview['confirmationRequired'],preview
 return req(c,'/actions/workflow',{'actionId':action,'sourceRequestId':source,'contextToken':preview['contextToken'],'confirmHistorical':False})
def own_candidates(c,v):
 for _ in range(12):
  if images(v):return v
  choice=next((x for x in actions(v) if x['id'].startswith('OWN_MATCH|') and ('推荐下' in x['label'] or '保留上装' in x['label'])),None)
  if choice:v=c.workflow(choice['id']);continue
  views=c.call('/photo-recognition/current');confirm=next((x for x in views if x['status']=='NEEDS_CONFIRMATION'),None)
  if confirm:
   top=next(g for g in confirm['result']['garments'] if g['category']=='TOP');fields=top.get('evidence',{}).get('confirmationFields',[]);assert fields and set(fields)<={'COLOR','CATEGORY'},fields
   ready=c.call('/photo-recognition/confirm',{'id':confirm['id'],'revision':confirm['revision'],'requestId':str(uuid.uuid4()),'garmentId':top['anchorId'],'mode':'CONFIRM_FIELDS','color':a.known_top_color if 'COLOR' in fields else None,'category':'TOP' if 'CATEGORY' in fields else None,'fit':None,'pattern':None,'polygon':[]})
   v=c.wait(c.call('/photo-recognition/continue',{'id':ready['id'],'revision':str(ready['revision'])}));continue
  direction=next((x for x in views if x['status']=='NEEDS_DIRECTION'),None)
  if direction:v=c.wait(c.call('/photo-recognition/retry',{'id':direction['id'],'revision':str(direction['revision']),'sourceCategory':'TOP'}));continue
  raise AssertionError('No safe photo continuation: '+text(v))
 raise AssertionError('Too many photo steps')
def board(c,image):
 selected,reply=req(c,'/actions/select',{'action':image['selectionAction']})
 if images(reply) and any(x['id'] in {'TRY_ON','TRY_ON_PHOTO'} for x in actions(reply)):return selected,reply
 end=time.monotonic()+240
 while time.monotonic()<end:
  state=c.call('/actions/board-state')
  if state.get('state')=='COMPLETE':
   v=c.wait(state)
   if images(v):step(state['requestId'],v);return state['requestId'],v
  time.sleep(1)
 raise AssertionError('Board did not complete')
def receipt(c,request):
 with m.fixtures.database_module.database() as db,db.cursor() as cur:
  cur.execute('SELECT task_id FROM agent_plan_receipts WHERE request_id=%s AND scoped_user_id=(SELECT scoped_user_id FROM storefront_journeys WHERE id=%s)',(request,c.journey));rows=cur.fetchall();assert rows,'No paid-task receipt'
  return rows[-1]['task_id']
def await_result(c,r):
 end=time.monotonic()+600
 while time.monotonic()<end:
  for e in c.call('/events'):
   if e.get('sourceRequestId')!=r:continue
   if e['kind']=='IMAGE':
    pending.pop(r,None);data=c.call(e['imageUrl'].replace('/api/storefront',''),raw=True);assert len(data)>10000;(a.out/(r+'.png')).write_bytes(data);return e
   assert '图片任务未完成' not in e.get('text',''),e.get('text')
  time.sleep(2)
 raise AssertionError('Paid result missing: '+r)
def quote_result(c,event):
 selector={'requestId':event['sourceRequestId'],'role':'assistant','index':0,'eventId':event['id']};view=c.call('/image-quotes/prepare',selector);assert view['kind']=='RESULT_IMAGE';return selector
def quoted_check(c,r,v,pants):
 assert images(v),'No real quoted outfit image: '+text(v)
 events=m.audit(c,r);composed=[e['details'] for e in events if e['kind']=='QUOTED_OUTFIT_COMPOSED'];assert composed,events
 garments=composed[-1]['garments'];bottom=next(g for g in garments if g['role']=='BOTTOM');top=next(g for g in garments if g['role']=='TOP')
 assert bottom['candidateCode']==pants,'Quoted pants were replaced by a newer selection'
 assert top['scope']=='TEMPORARY_UPLOAD' and top['origin']['referenceId']==report['ownTop'],top
 assert not any(e['kind']=='PLAN_REJECTED' for e in events),'Quote plan still selected unavailable tools'
 assert not any(e['kind']=='QUOTED_TRYON_SUBMITTED' for e in events),'Plain composition started paid fitting'
 with m.fixtures.database_module.database() as db,db.cursor() as cur:
  cur.execute('SELECT COUNT(*) n FROM agent_plan_receipts WHERE request_id=%s',(r,));assert cur.fetchone()['n']==0,'Plain composition created an async image task'
 assert any(x['id'] in {'TRY_ON','TRY_ON_PHOTO'} for x in actions(v)),actions(v)
 safe=[e for e in events if e['kind'] in {'IMAGE_QUOTE_BOUND','QUOTED_GARMENTS_RESOLVED','QUOTED_OUTFIT_COMPOSED','PLAN_HANDOFF','TOOL_ARGUMENTS_REJECTED'}]
 (a.out/(r+'-handoff.json')).write_text(json.dumps(safe,ensure_ascii=False,indent=2,default=str),encoding='utf-8')
 return {'request':r,'bottom':bottom,'top':top,'actions':actions(v)}
with m.fixtures.test_device() as token:
 c=m.h.Client(token)
 try:
  c.start(member=True);report['journey']=c.journey;save();consent=c.call('/journeys/'+c.journey+'/photo-consent');c.call('/journeys/'+c.journey+'/photo-consent',{'consentVersion':consent['consentVersion'],'granted':True})
  send(c,image=a.fixture,purpose='REPLACE_PERSON')
  if a.catalog_first:r,v=send(c,text_value='从外部目录给我一套蓝色上衣配白色长裤，只要一套，不要使用我照片里的衣服。')
  else:r,v=req(c,'/messages/from-current-photo',{'photoId':c.call('/person-photo')['photoId']});v=own_candidates(c,v)
  candidates=[x for x in images(v) if x.get('selectionAction')];assert candidates,text(v);original=candidates[0]
  bid,b=board(c,original);fit,v=workflow(c,'TRY_ON',bid);pending[fit]=True;report['firstTask']=receipt(c,fit);save();event=await_result(c,fit)
  with m.fixtures.database_module.database() as db,db.cursor() as cur:
   cur.execute('SELECT option_json FROM outfit_image_provenance WHERE task_id=%s AND journey_id=%s',(report['firstTask'],c.journey));snapshot=json.loads(cur.fetchone()['option_json']);pants=next(g['candidateCode'] for g in snapshot['garments'] if g['role']=='BOTTOM')
   if a.catalog_first:assert all(g['scope']=='EXTERNAL_CANDIDATE' for g in snapshot['garments']),snapshot
  note('real_tryon_has_immutable_outfit_provenance',{'task':report['firstTask'],'request':fit})
  if a.catalog_first:
   r,v=req(c,'/messages/from-current-photo',{'photoId':c.call('/person-photo')['photoId']});v=own_candidates(c,v);candidates=[x for x in images(v) if x.get('selectionAction')]
  with m.fixtures.database_module.database() as db,db.cursor() as cur:
   cur.execute('SELECT state_json FROM fashion_visual_guide_state WHERE journey_id=%s',(c.journey,));state=json.loads(cur.fetchone()['state_json']);report['ownTop']=next(x['id'] for x in state['mainSearch']['plan']['references'] if x['type']=='TEMPORARY_GARMENT');save()
  # Change the mutable selection before quoting the old result.
  if not a.catalog_first:workflow(c,'BACK_TO_CANDIDATES',bid)
  other=next(x for x in candidates if x['selectionAction']['candidateId']!=pants);new_bid,_=board(c,other)
  selector=quote_result(c,event);r,v=send(c,text_value='保留这张试穿图里的裤子，搭配我原照片里的白色印花上衣。先给我看真实单品拼图，不要试穿。',quote=selector)
  note('quote_old_result_uses_original_pants_and_owned_top',quoted_check(c,r,v,pants))
  # Repeating the exact request must return its saved response without a second tool/model execution.
  before=m.audit(c,r);_,replayed=send(c,text_value='保留这张试穿图里的裤子，搭配我原照片里的白色印花上衣。先给我看真实单品拼图，不要试穿。',quote=selector,request_id=r)
  assert len(images(replayed))==len(images(v));assert len([e for e in m.audit(c,r) if e['kind'] in {'MODEL_INPUT','TOOL_INPUT'}])==len([e for e in before if e['kind'] in {'MODEL_INPUT','TOOL_INPUT'}]);note('same_quoted_request_is_idempotent')
  # Quote a catalog card too, independently of the active candidate page.
  with m.fixtures.database_module.database() as db,db.cursor() as cur:
   cur.execute("SELECT request_id,payload_json FROM storefront_web_timeline WHERE journey_id=%s AND role='assistant' ORDER BY id",(c.journey,));pages=cur.fetchall()
  card=None;card_pants=candidates[0]['selectionAction']['candidateId']
  for page in pages:
   for index,image in enumerate(json.loads(page['payload_json']).get('attachments',[])):
    if (image.get('selectionAction') or {}).get('candidateId')==card_pants:card={'requestId':page['request_id'],'role':'assistant','index':index,'eventId':0};break
   if card:break
  assert card;assert c.call('/image-quotes/prepare',card)['kind']=='CATALOG_ITEM'
  cr,cv=send(c,text_value='就是引用的这条裤子，和我原照片里的白色印花上衣搭配，给我看单品拼图，不要试穿。',quote=card)
  note('quoted_catalog_card_uses_exact_same_garment',quoted_check(c,cr,cv,card_pants))
  # Explicit paid intent on a quoted board goes through the dedicated authorization check.
  quoted_board={'requestId':cr,'role':'assistant','index':0,'eventId':0};c.call('/image-quotes/prepare',quoted_board)
  rr,rv=send(c,text_value='把这张拼图里的这套衣服试穿到我身上，使用我已上传的本人照片。',quote=quoted_board);pending[rr]=True;paid=receipt(c,rr);result=await_result(c,rr)
  events=m.audit(c,rr);assert any(e['kind']=='QUOTED_TRYON_SUBMITTED' for e in events),'Dedicated quoted fitting was not used'
  note('explicit_quoted_tryon_finishes_at_its_original_message',{'request':rr,'task':paid,'event':result['id']})
  report['passed']=True;save()
 except Exception as error:report.update(passed=False,error=type(error).__name__+': '+str(error)[:1800]);save();raise
 finally:
  for r in list(pending):
   try:await_result(c,r)
   except Exception as error:report.setdefault('pendingErrors',[]).append(str(error)[:500])
  c.close();save()
