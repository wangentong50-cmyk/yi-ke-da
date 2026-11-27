"""Real isolated photo flow: confirm pants, select a top, switch to own top, then retry after old budget expires."""
import argparse,importlib.util,json,pathlib,time,uuid
ROOT=pathlib.Path(__file__).resolve().parents[1]
p=argparse.ArgumentParser(description=__doc__);p.add_argument('--fixture',type=pathlib.Path,required=True);p.add_argument('--out',type=pathlib.Path,required=True);a=p.parse_args();a.out.mkdir(parents=True,exist_ok=True)
s=importlib.util.spec_from_file_location('m',ROOT/'scripts/test-search-contract-live-matrix.py');m=importlib.util.module_from_spec(s);s.loader.exec_module(m)
report={'usesCustomerSession':False,'checks':{},'steps':[]}
def save():(a.out/'report.json').write_text(json.dumps(report,ensure_ascii=False,default=str,indent=2),encoding='utf-8')
def body(v):return v.get('reply') or v
def images(v):return body(v).get('attachments') or []
def text(v):return body(v).get('text') or v.get('message','')
def record(r,v):report['steps'].append({'request':r,'text':text(v),'images':len(images(v))});save();return r,v
def req(c,path,payload):
 r=str(uuid.uuid4());return record(r,c.wait(c.call(path,payload,request_id=r)))
def send(c,message):r,v,_=m.send(c,text_value=message);return record(r,v)
def check(k,v=True):assert v,k;report['checks'][k]=v;save();print(k+'=PASS',flush=True)
def rows(sql,args=()):
 with m.fixtures.database_module.database() as db,db.cursor() as cur:cur.execute(sql,args);return cur.fetchall()
def observation(c):
 r=rows('SELECT observation_id,status,result_json,retry_generation,expires_at FROM storefront_photo_observations WHERE journey_id=%s ORDER BY id DESC LIMIT 1',(c.journey,));assert r,'No background observation';return r[0]
def audit(c,r):
 e=m.audit(c,r);(a.out/(r+'.json')).write_text(json.dumps(e,ensure_ascii=False,default=str,indent=2),encoding='utf-8');return e
def confirm(c,category):
 views=c.call('/photo-recognition/current');view=next((v for v in views if v['status']=='NEEDS_CONFIRMATION' and any(g['category']==category for g in v['result']['garments'])),None)
 if not view:return None
 garment=next(g for g in view['result']['garments'] if g['category']==category)
 # Fixture is a public, clothed person: white graphic tee and gray washed trousers.
 confirmed=c.call('/photo-recognition/confirm',{'id':view['id'],'revision':view['revision'],'requestId':str(uuid.uuid4()),'garmentId':garment['anchorId'],'mode':'CONFIRM_FIELDS','color':'WHITE' if category=='TOP' else 'GRAY','category':category,'fit':None,'pattern':None,'polygon':[]})
 return req(c,'/photo-recognition/continue',{'id':confirmed['id'],'revision':str(confirmed['revision'])})
with m.fixtures.test_device() as token:
 c=m.h.Client(token)
 try:
  c.start(member=True);report['journey']=c.journey;save()
  consent=c.call('/journeys/'+c.journey+'/photo-consent');c.call('/journeys/'+c.journey+'/photo-consent',{'consentVersion':consent['consentVersion'],'granted':True})
  r,v,_=m.send(c,image=a.fixture,purpose='REPLACE_PERSON');record(r,v)
  r,v=req(c,'/messages/from-current-photo',{'photoId':c.call('/person-photo')['photoId']})
  for _ in range(12):
   views=c.call('/photo-recognition/current');direction=next((x for x in views if x['status']=='NEEDS_DIRECTION'),None)
   if direction:r,v=req(c,'/photo-recognition/retry',{'id':direction['id'],'revision':str(direction['revision']),'sourceCategory':'BOTTOM'});continue
   if any(x['status'] in {'READY','NEEDS_CONFIRMATION'} and any(g['category']=='BOTTOM' for g in x['result']['garments']) for x in views):break
   time.sleep(1)
  confirmed=confirm(c,'BOTTOM')
  if confirmed:r,v=confirmed
  else:
   ready=next(x for x in views if x['status']=='READY');r,v=req(c,'/photo-recognition/continue',{'id':ready['id'],'revision':str(ready['revision'])})
  choices=[x for x in images(v) if x.get('selectionAction')];assert choices,text(v);check('own_pants_returns_top_candidates')
  r,v=req(c,'/actions/select',{'action':choices[0]['selectionAction']})
  until=time.monotonic()+300
  while time.monotonic()<until:
   state=c.call('/actions/board-state')
   if state.get('state')=='COMPLETE':
    board=c.wait(state)
    if images(board):record(state['requestId'],board);break
   time.sleep(1)
  else:raise AssertionError('Photo + catalog board did not complete')
  check('first_mixed_pair_completes')
  before=observation(c);report['observation']=before['observation_id'];report['originalExpiry']=str(before['expires_at']);save()
  r,v=send(c,'嗯，你看看能不能用我自己衣服啊，自己上衣配一个裤子，我想要浅色的，最好是蓝色或者白色的，其他的也可以吧？');events=audit(c,r)
  confirmed=confirm(c,'TOP')
  if confirmed:r,v=confirmed;events+=audit(c,r)
  assert images(v),text(v);check('switching_to_own_top_returns_pants')
  bound=[e['details'] for e in events if e['kind']=='PHOTO_ANCHOR_BOUND'];assert bound,'No exact photo handoff'
  current=observation(c);inventory=json.loads(current['result_json']);check('full_inventory_keeps_both_slots',{'TOP','BOTTOM'} <= {g['category'] for g in inventory['garments']})
  anchor=next(g for g in inventory['garments'] if g['anchorId']==bound[-1]['garment']);check('new_anchor_is_own_top',anchor['category']=='TOP' and bound[-1]['target']['category']=='BOTTOM')
  check('original_pixels_unchanged',inventory['contentHash']==json.loads(before['result_json'])['contentHash'])
  policies=[e['details'].get('constraints',[]) for e in events if e['kind']=='COLOR_POLICY'];policies=[x for group in policies for x in group]
  alternatives=[x for x in policies if x.get('value') in {'BLUE','LIGHT_BLUE','WHITE'} and x.get('anyOfGroup')]
  check('blue_or_white_remains_an_alternative_group',any(x['value'] in {'BLUE','LIGHT_BLUE'} for x in alternatives)
        and any(x['value']=='WHITE' for x in alternatives) and len({x['anyOfGroup'] for x in alternatives})==1
        and all(x.get('requirement')=='PREFERRED' for x in alternatives))
  old_key='photo:'+before['observation_id']
  while True:
   budget=rows('SELECT deadline_at,GREATEST(0,TIMESTAMPDIFF(SECOND,NOW(),deadline_at)+1) wait_seconds FROM agent_request_recovery WHERE journey_id=%s AND request_id=%s',(c.journey,old_key))[0]
   if not budget['wait_seconds']:break
   print('waiting_for_original_budget_to_expire_seconds='+str(budget['wait_seconds']),flush=True);time.sleep(min(25,budget['wait_seconds']))
  retry,v=req(c,'/actions/workflow',{'actionId':'PHOTO_OBSERVATION_RETRY|'+before['observation_id']})
  until=time.monotonic()+180
  while time.monotonic()<until:
   waiting=rows('SELECT resume_request_id,status FROM storefront_photo_observation_waits WHERE journey_id=%s AND request_id=%s',(c.journey,retry))
   current=observation(c)
   if waiting and waiting[0]['status'] in {'ENQUEUED','DONE'} and current['status'] not in {'QUEUED','RUNNING'}:
    resume=waiting[0]['resume_request_id'];v=c.wait({'requestId':resume});record(resume,v);audit(c,resume);break
   time.sleep(1)
  else:raise AssertionError('Explicit retry never resumed')
  confirmed=confirm(c,'TOP')
  if confirmed:r,v=confirmed;audit(c,r)
  current=observation(c);check('explicit_retry_generation_increments',current['retry_generation']==before['retry_generation']+1)
  check('retry_preserves_original_expiry',current['expires_at']==before['expires_at'])
  fresh=rows('SELECT model_calls,deadline_at FROM agent_request_recovery WHERE journey_id=%s AND request_id=%s',(c.journey,old_key+':g'+str(current['retry_generation'])))[0]
  check('new_visual_call_really_ran',fresh['model_calls']>0 and fresh['deadline_at']>budget['deadline_at'])
  assert current['status'] in {'READY','NEEDS_CONFIRMATION'},current['status'];assert images(v),text(v)
  check('delayed_retry_returns_pants_again');check('completed')
 except Exception as error:report['error']=str(error);save();raise
 finally:c.close();save()
