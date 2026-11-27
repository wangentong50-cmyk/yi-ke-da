"""Isolated guest regression: ambiguous quote -> scene outfits -> own pants/three outfits -> single item."""
import argparse,base64,hashlib,importlib.util,json,pathlib,time,uuid
ROOT=pathlib.Path(__file__).resolve().parents[1]
p=argparse.ArgumentParser();p.add_argument('--fixture',type=pathlib.Path,required=True);p.add_argument('--out',type=pathlib.Path,required=True);p.add_argument('--only-transition',action='store_true');a=p.parse_args();a.out.mkdir(parents=True,exist_ok=True)
s=importlib.util.spec_from_file_location('m',ROOT/'scripts/test-search-contract-live-matrix.py');m=importlib.util.module_from_spec(s);s.loader.exec_module(m)
report={'usesCustomerSession':False,'checks':{},'steps':[]}
def save():(a.out/'report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2,default=str),encoding='utf-8')
def check(k,ok=True):assert ok,k;report['checks'][k]=True;save();print(k+'=PASS',flush=True)
def body(v):return v.get('reply') or v
def images(v):return body(v).get('attachments') or []
def rows(sql,args):
 with m.fixtures.database_module.database() as db,db.cursor() as c:c.execute(sql,args);return c.fetchall()
def record(c,r,v):
 e=m.audit(c,r);(a.out/(r+'.json')).write_text(json.dumps(e,ensure_ascii=False,indent=2,default=str),encoding='utf-8');report['steps'].append({'request':r,'text':body(v).get('text'),'images':len(images(v))});save();return r,v,e
def send(c,text,quotes=None,**kw):
 if quotes is None:r,v,_=m.send(c,text_value=text,**kw);return record(c,r,v)
 boundary='QuoteRegression'+uuid.uuid4().hex;parts=[]
 for k,value in {'text':text,'imageQuotes':json.dumps(quotes)}.items():parts.append(f'--{boundary}\r\nContent-Disposition: form-data; name="{k}"\r\n\r\n{value}\r\n'.encode())
 parts.append(f'--{boundary}--\r\n'.encode());q=c.call('/messages',b''.join(parts),content_type='multipart/form-data; boundary='+boundary);return record(c,q['requestId'],c.wait(q))
def workflow(c,action,source):
 r=str(uuid.uuid4());q=c.call('/actions/workflow',{'actionId':action,'sourceRequestId':source},request_id=r);return record(c,r,c.wait(q))
def verify_outfits(c,v,count):
 assert len(images(v))==count,body(v)
 fixed=[];tops=[]
 for image in images(v):
  url=image.get('dataUrl','')
  if url.startswith('data:image/'):(a.out/f'board-{len(report["steps"])}-{len(fixed)+1}.png').write_bytes(base64.b64decode(url.split(',',1)[1]))
  elif url.startswith('/api/storefront/'):(a.out/f'board-{len(report["steps"])}-{len(fixed)+1}.png').write_bytes(c.call(url.removeprefix('/api/storefront'),raw=True))
  action=image['selectionAction'];assert action['type']=='EXTERNAL_OUTFIT',action
  result=rows('SELECT options_json FROM fashion_external_outfit_pages WHERE scoped_user_id=(SELECT scoped_user_id FROM storefront_journeys WHERE id=%s) AND recommendation_id=%s',(c.journey,action['recommendationId']))
  option=next(x for x in json.loads(result[0]['options_json']) if x['rank']==action['ordinal']);own=next(g for g in option['garments'] if g['role']=='BOTTOM')
  assert own['scope']=='TEMPORARY_UPLOAD' and own['origin']['sourceHash']==hashlib.sha256(a.fixture.read_bytes()).hexdigest(),own
  fixed.append(own['origin']['referenceId']);tops.append(next(g['candidateCode'] for g in option['garments'] if g['role']=='TOP'))
 assert len(set(fixed))==1 and len(set(tops))==count,(fixed,tops)
 return fixed[0],set(tops)
with m.fixtures.test_device() as token:
 c=m.h.Client(token)
 try:
  c.start();report['journey']=c.journey;save();consent=c.call('/journeys/'+c.journey+'/photo-consent');c.call('/journeys/'+c.journey+'/photo-consent',{'consentVersion':consent['consentVersion'],'granted':True})
  upload,v,e=send(c,'保存这张本人照片供后面搭配使用，不要试穿。',image=a.fixture,purpose='REPLACE_PERSON')
  until=time.monotonic()+140
  while time.monotonic()<until:
   obs=rows('SELECT status FROM storefront_photo_observations WHERE journey_id=%s ORDER BY uploaded_at DESC LIMIT 1',(c.journey,))
   if obs and obs[0]['status'] not in {'QUEUED','RUNNING'}:break
   time.sleep(2)
  if not a.only_transition:
   r,v,e=send(c,'独立找几条灰色或者棕色长裤，先看单件，不搭配、不试穿。');assert len(images(v))>=2,body(v)
   quotes=[{'requestId':r,'role':'assistant','index':i,'eventId':0} for i in range(2)]
   for q in quotes:c.call('/image-quotes/prepare',q)
   r,v,e=send(c,'你试试这一套能不能，也穿到我身上试一试吧。',quotes)
   check('two_pants_do_not_trigger_an_arbitrary_paid_outfit',not images(v) and not any(x['kind'] in {'TASK_START','QUOTED_TRYON_SUBMITTED'} for x in e))
   check('question_names_the_actual_pants_choices','上衣还是裤子' not in body(v).get('text','') and any(w in body(v).get('text','') for w in ['裤','下装','图1','图2']))
  r,v,e=send(c,'先不用我自己的衣服，随便推荐三套衣服，要求颜色鲜亮一点，要简约的，不要试穿。');check('scene_request_returns_three_selectable_outfits',len(images(v))==3 and all(x.get('selectionAction',{}).get('type')=='EXTERNAL_OUTFIT' for x in images(v)))
  r,v,e=send(c,'呃，你结合我自己的裤子吧，我自己照片里面的裤子，我想选三件上衣搭配我这个裤子给我出三套穿搭吧。')
  if not images(v):
   pending=next((x for x in c.call('/photo-recognition/current') if x['status']=='NEEDS_CONFIRMATION'),None);assert pending,body(v)
   g=next(x for x in pending['result']['garments'] if x['category']=='BOTTOM');fields=g['evidence']['confirmationFields'];assert set(fields)<={'COLOR','CATEGORY'},fields
   confirmed=c.call('/photo-recognition/confirm',{'id':pending['id'],'revision':pending['revision'],'requestId':str(uuid.uuid4()),'garmentId':g['anchorId'],'mode':'CONFIRM_FIELDS','color':'WHITE' if 'COLOR' in fields else None,'category':'BOTTOM' if 'CATEGORY' in fields else None,'fit':None,'pattern':None,'polygon':[]})
   rid=str(uuid.uuid4());r,v,e=record(c,rid,c.wait(c.call('/photo-recognition/continue',{'id':confirmed['id'],'revision':str(confirmed['revision'])},request_id=rid)));report['confirmationUsed']=True;save()
  original_pants,first_tops=verify_outfits(c,v,3);check('own_pants_receive_three_complete_selectable_outfits')
  check('outfit_request_executes_fixed_source_retrieval',any(x['kind']=='TASK_DELIVERY_CHECK' for x in e) and any(x['kind']=='TOOL_INPUT' and 'search_quoted_companions' in str(x['details']) for x in e))
  check('recommendation_does_not_submit_tryon',not any(x['kind'] in {'TASK_START','QUOTED_TRYON_SUBMITTED'} for x in e))
  more=next(x for x in (v.get('actions') or body(v).get('actions') or []) if x['id'].startswith('GARMENT_MORE|'));r,v,e=workflow(c,more['id'],r)
  actual=len(images(v));assert 0<actual<=3,body(v)
  if actual<3:
   retrieval=next(x['details'] for x in reversed(e) if x['kind']=='TASK_TARGET_RETRIEVAL');assert retrieval['qualified']<3,retrieval
   report['nextBatchHasFewerQualifiedItems']=actual;save()
  next_pants,next_tops=verify_outfits(c,v,actual)
  saved=rows('SELECT state_json FROM fashion_visual_guide_state WHERE journey_id=%s',(c.journey,));assert json.loads(saved[0]['state_json'])['garmentTask']['query']['outfitCount']==3
  check('next_batch_preserves_original_pants_and_requested_outfit_count',next_pants==original_pants);check('next_batch_changes_all_catalog_tops',not first_tops.intersection(next_tops))
  r,v,e=send(c,'换个任务，独立找一件红色T恤，只挑单品，不要整套，不保留原衣物，不用试穿。');check('independent_single_item_clears_photo_outfit_mode',bool(images(v)) and all(x.get('selectionAction',{}).get('type')!='EXTERNAL_OUTFIT' for x in images(v)))
  check('completed')
 except BaseException as ex:report['error']=type(ex).__name__+': '+str(ex);save();raise
 finally:
  try:c.close()
  except Exception:pass
