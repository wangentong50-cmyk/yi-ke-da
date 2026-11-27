"""Isolated sequence: catalog -> quote -> try-on upload -> typed own-photo switch -> independent search.
Uses a public/synthetic fixture only. Never replays customer requests or photos.
"""
import argparse,base64,importlib.util,json,pathlib,time,uuid
ROOT=pathlib.Path(__file__).resolve().parents[1]
p=argparse.ArgumentParser();p.add_argument('--role',choices=['TOP','BOTTOM'],required=True);p.add_argument('--fixture',type=pathlib.Path,required=True);p.add_argument('--out',type=pathlib.Path,required=True);a=p.parse_args();a.out.mkdir(parents=True,exist_ok=True)
s=importlib.util.spec_from_file_location('m',ROOT/'scripts/test-search-contract-live-matrix.py');m=importlib.util.module_from_spec(s);s.loader.exec_module(m)
report={'usesCustomerSession':False,'role':a.role,'steps':[],'checks':{}}
def save():(a.out/'report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2,default=str),encoding='utf-8')
def body(v):return v.get('reply') or v
def images(v):return body(v).get('attachments') or []
def actions(v):return v.get('actions') or body(v).get('actions') or []
def check(k,condition=True):assert condition,k;report['checks'][k]=True;save();print(k+'=PASS',flush=True)
def record(c,r,v,path):
 report['steps'].append({'request':r,'path':path,'text':body(v).get('text'),'images':len(images(v))});save()
 events=m.audit(c,r);(a.out/(r+'.json')).write_text(json.dumps(events,ensure_ascii=False,indent=2,default=str),encoding='utf-8');return r,v,events
def send(c,**kw):r,v,_=m.send(c,**kw);return record(c,r,v,'/messages')
def req(c,path,data):r=str(uuid.uuid4());return record(c,r,c.wait(c.call(path,data,request_id=r)),path)
def rows(sql,args):
 with m.fixtures.database_module.database() as db,db.cursor() as cur:cur.execute(sql,args);return cur.fetchall()
def saved_task(c,r):
 result=rows("SELECT JSON_EXTRACT(progress_json,'$.internalGarmentTask') task FROM storefront_web_request WHERE journey_id=%s AND request_id=%s",(c.journey,r));return json.loads(result[0]['task']) if result and result[0]['task'] else None
def select_board(c,image):
 r,v,e=req(c,'/actions/select',{'action':image['selectionAction']})
 if images(v):return r,v
 until=time.monotonic()+200
 while time.monotonic()<until:
  state=c.call('/actions/board-state')
  if state.get('state')=='COMPLETE':
   r,v,e=record(c,state['requestId'],c.wait(state),'/actions/board-state');assert images(v),body(v).get('text') or v.get('message') or v.get('code');return r,v
  if state.get('state') in {'FAILED','UNAVAILABLE'}:raise AssertionError('Board failed: '+str(state))
  time.sleep(2)
 raise AssertionError('Board did not finish')
def workflow(c,action,source):
 view=c.call('/actions/prepare',{'actionId':action,'sourceRequestId':source});assert not view['confirmationRequired']
 return req(c,'/actions/workflow',{'actionId':action,'sourceRequestId':source,'contextToken':view['contextToken'],'confirmHistorical':False})
with m.fixtures.test_device() as token:
 c=m.h.Client(token)
 try:
  c.start(member=True);report['journey']=c.journey;save()
  consent=c.call('/journeys/'+c.journey+'/photo-consent');c.call('/journeys/'+c.journey+'/photo-consent',{'consentVersion':consent['consentVersion'],'granted':True})
  r,v,e=send(c,text_value='从外部目录推荐一套蓝色上衣配白色长裤，只要一套，不用我自己的衣服，不要试穿。');assert images(v),body(v).get('text')
  bid,b=select_board(c,images(v)[0]);check('ordinary_catalog_selection_and_board')
  quote={'requestId':bid,'role':'assistant','index':0};c.call('/image-quotes/prepare',quote)
  r,v,e=send(c,text_value='保留这套里的上衣，只给它找黑色长裤，不用试穿。',quote=quote);assert images(v),body(v).get('text')
  task=saved_task(c,r);check('setup_has_real_quoted_task',bool(task) and task['conditions']['preserved'][0]['origin']=='QUOTED')
  bid,b=select_board(c,images(v)[0]);workflow(c,'TRY_ON_PHOTO',bid)
  upload,v,e=send(c,image=a.fixture,purpose='TRY_ON');check('photo_uploaded_through_actual_tryon_entry',any(x['kind']=='ASYNC_TOOL_OUTCOME' for x in e) or '试穿' in body(v).get('text',''))
  until=time.monotonic()+100;observation=None
  while time.monotonic()<until:
   found=rows("SELECT observation_id,status,result_json,source_asset_id,source_asset_version FROM storefront_photo_observations WHERE journey_id=%s ORDER BY uploaded_at DESC LIMIT 1",(c.journey,))
   if found and found[0]['status'] not in {'QUEUED','RUNNING'}:observation=found[0];break
   time.sleep(2)
  assert observation,'No background original observation';inventory=json.loads(observation['result_json']);source=next(g for g in inventory['garments'] if g['category']==a.role);report['observation']=observation['observation_id'];save();check('original_inventory_retains_requested_slot')
  message='现在不用目录上衣了，用我自己照片里的蓝色上衣，给它找一条裤子，最好是深色牛仔裤，不用试穿。' if a.role=='TOP' else '现在不用目录衣物了，保留我自己照片里的浅色条纹裤子，给它找浅色上衣，白色或者浅蓝色都可以，不用试穿。'
  r,v,e=send(c,text_value=message);check('typed_switch_reaches_guide',any(x['kind']=='GUIDE_CONTEXT' for x in e))
  if not images(v):
   views=c.call('/photo-recognition/current');pending=next((x for x in views if x['status']=='NEEDS_CONFIRMATION'),None);assert pending,body(v).get('text')
   g=next(x for x in pending['result']['garments'] if x['category']==a.role);fields=g['evidence']['confirmationFields'];assert fields and set(fields)<={'COLOR','CATEGORY'},fields
   confirmed=c.call('/photo-recognition/confirm',{'id':pending['id'],'revision':pending['revision'],'requestId':str(uuid.uuid4()),'garmentId':g['anchorId'],'mode':'CONFIRM_FIELDS','color':('BLUE' if a.role=='TOP' else 'WHITE') if 'COLOR' in fields else None,'category':a.role if 'CATEGORY' in fields else None,'fit':None,'pattern':None,'polygon':[]})
   r,v,e=req(c,'/photo-recognition/continue',{'id':confirmed['id'],'revision':str(confirmed['revision'])});report['attributeConfirmationUsed']=True;save()
  check('own_photo_search_actually_returns_candidates',bool(images(v)))
  task=saved_task(c,r);assert task, 'Missing durable task'
  fixed=task['preserved'];check('old_catalog_original_is_replaced_with_owned_photo',len(fixed)==1 and fixed[0]['scope']=='TEMPORARY_UPLOAD' and fixed[0]['role']==a.role and fixed[0]['origin']['sourceAssetId']==observation['source_asset_id'])
  check('durable_source_is_own_photo',task['conditions']['preserved'][0]['origin']=='OWN_PHOTO')
  check('correct_target_slot',all(x['role']==('BOTTOM' if a.role=='TOP' else 'TOP') for x in task['conditions']['garments']))
  check('retrieval_not_only_http_success',any(x['kind']=='TOOL_INPUT' and 'temporary_garment' in str(x['details']) for x in e))
  check('typed_search_does_not_submit_tryon',not any(x['kind']=='TOOL_INPUT' and 'try_on' in str(x['details']) for x in e))
  bid,b=select_board(c,images(v)[0]);check('own_candidates_can_be_selected_and_composed',bool(images(b)))
  image=images(b)[0];url=image.get('dataUrl') or image.get('url') or image.get('imageUrl');preview=base64.b64decode(url.split(',',1)[1]) if url.startswith('data:') else c.call(url.replace('/api/storefront','',1),raw=True);(a.out/'own-board.png').write_bytes(preview)
  r,v,e=send(c,text_value='换个任务，现在独立找一件红色T恤，不继续前面的搭配，不保留原衣物，也不用试穿。');check('reverse_switch_returns_independent_candidates',bool(images(v)))
  current=rows("SELECT JSON_EXTRACT(state_json,'$.garmentTask') task FROM fashion_visual_guide_state WHERE journey_id=%s",(c.journey,));check('reverse_switch_clears_old_photo_task',not current or current[0]['task'] is None or current[0]['task']=='null')
  report['tryonEventsObserved']=[{'kind':x.get('kind'),'sourceRequestId':x.get('sourceRequestId')} for x in c.call('/events') if x.get('sourceRequestId')==upload];save();check('completed')
 except BaseException as ex:report['error']=str(ex);save();raise
 finally:
  try:c.end()
  except Exception:pass
