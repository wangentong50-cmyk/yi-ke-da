"""Real multi-quote acceptance using isolated accounts and a public/synthetic fixture only."""
import argparse,base64,hashlib,importlib.util,json,pathlib,time,uuid
ROOT=pathlib.Path(__file__).resolve().parents[1]
p=argparse.ArgumentParser();p.add_argument('--out',type=pathlib.Path,required=True);p.add_argument('--own-fixture',type=pathlib.Path);p.add_argument('--paid',action='store_true');p.add_argument('--own-only',action='store_true');a=p.parse_args();a.out.mkdir(parents=True,exist_ok=True)
s=importlib.util.spec_from_file_location('m',ROOT/'scripts/test-search-contract-live-matrix.py');m=importlib.util.module_from_spec(s);s.loader.exec_module(m)
report={'checks':{},'steps':[],'usesCustomerSession':False,'paidRequested':a.paid}
def save():(a.out/'report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2,default=str),encoding='utf-8')
def check(name,ok=True):assert ok,name;report['checks'][name]=True;save();print(name+'=PASS',flush=True)
def body(v):return v.get('reply') or v
def images(v):return body(v).get('attachments') or []
def rows(sql,args):
 with m.fixtures.database_module.database() as db,db.cursor() as c:c.execute(sql,args);return c.fetchall()
def record(c,r,v):
 events=m.audit(c,r);(a.out/(r+'.json')).write_text(json.dumps(events,ensure_ascii=False,indent=2,default=str),encoding='utf-8');report['steps'].append({'request':r,'text':body(v).get('text') or v.get('message'),'images':len(images(v))});save();return r,v,events
def send(c,text,quotes=None):
 if quotes is None:r,v,_=m.send(c,text_value=text);return record(c,r,v)
 boundary='MultiQuote'+uuid.uuid4().hex;parts=[]
 for name,value in {'text':text,'imageQuotes':json.dumps(quotes)}.items():parts.append(f'--{boundary}\r\nContent-Disposition: form-data; name="{name}"\r\n\r\n{value}\r\n'.encode())
 parts.append(f'--{boundary}--\r\n'.encode());queued=c.call('/messages',b''.join(parts),content_type='multipart/form-data; boundary='+boundary);return record(c,queued['requestId'],c.wait(queued))
def selector(r,index):return {'requestId':r,'role':'assistant','index':index,'eventId':0}
def prepare(c,selectors):
 for item in selectors:c.call('/image-quotes/prepare',item)
def catalog_code(image):return image['selectionAction']['candidateId']
def save_image(c,v,name):
 image=images(v)[0];url=image.get('dataUrl') or image.get('url');data=base64.b64decode(url.split(',',1)[1]) if url.startswith('data:') else c.call(url.replace('/api/storefront','',1),raw=True);(a.out/name).write_bytes(data)
def verify(c,r,v,events,expected=None,own=False,paid=False):
 assert images(v),body(v)
 composed=[e['details'] for e in events if e['kind']=='QUOTED_OUTFIT_COMPOSED'];assert composed,'No actual composition'
 garments=composed[-1]['garments'];assert len(garments)==2 and {g['role'] for g in garments}=={'TOP','BOTTOM'},garments
 if expected is not None:assert {g['candidateCode'] for g in garments}==set(expected),garments
 if own:
  top=next(g for g in garments if g['role']=='TOP');bottom=next(g for g in garments if g['role']=='BOTTOM')
  assert top['scope']=='TEMPORARY_UPLOAD' and top.get('origin') and top['origin']['sourceHash']==hashlib.sha256(a.own_fixture.read_bytes()).hexdigest(),garments
  assert bottom['candidateCode']==report['expectedBottomCode'],garments
 assert len([e for e in events if e['kind']=='IMAGE_QUOTE_BOUND'])>=2
 if not paid:
  assert not any(e['kind']=='QUOTED_TRYON_SUBMITTED' for e in events)
  receipt=rows('SELECT COUNT(*) n FROM agent_plan_receipts WHERE request_id=%s AND scoped_user_id=(SELECT scoped_user_id FROM storefront_journeys WHERE id=%s)',(r,c.journey));assert receipt[0]['n']==0
 return garments
def reject(c,quotes):
 try:send(c,'组合这些图片，不用试穿',quotes)
 except AssertionError as ex:assert '409' in str(ex) or '400' in str(ex),str(ex);return
 raise AssertionError('Invalid multi-quote input was accepted')
with m.fixtures.test_device() as token:
 c=m.h.Client(token);other=None
 try:
  c.start(member=True);report['journey']=c.journey;save();consent=c.call('/journeys/'+c.journey+'/photo-consent');c.call('/journeys/'+c.journey+'/photo-consent',{'consentVersion':consent['consentVersion'],'granted':True})
  top_r,top_v,_=send(c,'独立找几件蓝色上衣，先看商品，不搭整套、不试穿。');tops=images(top_v);assert len(tops)>=2 and all(x.get('selectionAction',{}).get('candidateId') for x in tops[:2]),body(top_v)
  bottom_r,bottom_v,_=send(c,'另一个独立任务，找灰色或者棕色的长裤，两种颜色都可以，不保留之前的衣物，也不试穿。');bottoms=images(bottom_v);assert len(bottoms)>=2 and all(x.get('selectionAction',{}).get('candidateId') for x in bottoms[:2]),body(bottom_v)
  if not a.own_only:
   pair=[selector(top_r,0),selector(bottom_r,0)];prepare(c,pair)
   r,v,e=send(c,'只用这两张图片中的商品：图1上衣和图2裤子，原样组合一套搭配拼图，不用试穿，也不要生成新衣服。',pair)
   verify(c,r,v,e,[catalog_code(tops[0]),catalog_code(bottoms[0])]);check('two_catalog_quotes_compose_exact_items_without_paid_task');save_image(c,v,'two-catalog-board.png')
   timeline=c.call('/timeline');turn=next(t for t in timeline if t.get('requestId')==r and t.get('role')=='user');check('timeline_preserves_multiple_quotes',len(turn.get('quotes',[]))==2)
   four=[selector(top_r,0),selector(bottom_r,0),selector(top_r,1),selector(bottom_r,1)];prepare(c,four)
   r,v,e=send(c,'这4张只是供我指定选择。仅保留图1中的上衣和图4中的裤子，组合一套搭配拼图，不使用图2和图3，不试穿，不生成新衣物。',four)
   verify(c,r,v,e,[catalog_code(tops[0]),catalog_code(bottoms[1])]);check('four_quotes_choose_first_top_and_fourth_pants');save_image(c,v,'four-catalog-board.png')
   stored=rows('SELECT payload_json FROM storefront_web_request WHERE journey_id=%s AND request_id=%s',(c.journey,r));check('all_four_references_are_durable',len(json.loads(stored[0]['payload_json'])['quotes'])==4)
   chain=[selector(r,0),selector(top_r,1)];prepare(c,chain)
   r,v,e=send(c,'保留图1这套搭配里的裤子，把上衣换成图2这件商品上衣，其他不变，只做搭配拼图，不用试穿。',chain)
   verify(c,r,v,e,[catalog_code(tops[1]),catalog_code(bottoms[1])]);check('new_composed_result_can_be_quoted_again');save_image(c,v,'chained-board.png')
   look_r,look_v,_=send(c,'另找一套外部目录搭配，白色上衣配黑色裤子，只要1套，不用本人衣服，不试穿。');assert images(look_v),body(look_v)
   look_action=images(look_v)[0]['selectionAction'];assert look_action['type']=='EXTERNAL_OUTFIT',look_action
   stored=rows('SELECT options_json FROM fashion_external_outfit_pages WHERE scoped_user_id=(SELECT scoped_user_id FROM storefront_journeys WHERE id=%s) AND recommendation_id=%s',(c.journey,look_action['recommendationId']));option=next(o for o in json.loads(stored[0]['options_json']) if o['rank']==look_action['ordinal']);look_top=next(g for g in option['garments'] if g['role']=='TOP')
   unselected=[selector(look_r,0),selector(bottom_r,0)];prepare(c,unselected)
   r,v,e=send(c,'只保留图1里那件上衣，搭配图2这条商品裤子，原样组合一套拼图，不用图1原先的裤子，不试穿，不生成新衣服。',unselected)
   verify(c,r,v,e,[look_top['candidateCode'],catalog_code(bottoms[0])]);check('unselected_outfit_candidate_has_exact_frozen_garment_sources')
   reject(c,pair+pair+pair[:1]);check('five_quotes_rejected_before_execution')
   reject(c,[pair[0],pair[0]]);check('duplicate_quotes_rejected_before_execution')
   reject(c,[pair[0],selector('nonexistent-source',0)]);check('one_invalid_source_rejects_the_entire_request')
   # One terminal intentionally has one active customer. Use a different isolated
   # device for the foreign account so this check cannot invalidate the first journey.
   with m.fixtures.test_device() as foreign_token:
    other=m.h.Client(foreign_token);other.start(member=True);other_consent=other.call('/journeys/'+other.journey+'/photo-consent');other.call('/journeys/'+other.journey+'/photo-consent',{'consentVersion':other_consent['consentVersion'],'granted':True});reject(other,pair);check('other_account_cannot_reference_the_first_account_images');other.close();other=None
  if a.own_fixture:
   report['expectedBottomCode']=catalog_code(bottoms[0]);save()
   upload,v,_=m.send(c,text_value='保存这张本人照片供后面搭配使用，不要试穿。',image=a.own_fixture,purpose='REPLACE_PERSON');record(c,upload,v)
   until=time.monotonic()+120
   while time.monotonic()<until:
    obs=rows('SELECT status FROM storefront_photo_observations WHERE journey_id=%s ORDER BY uploaded_at DESC LIMIT 1',(c.journey,))
    if obs and obs[0]['status'] not in {'QUEUED','RUNNING'}:break
    time.sleep(2)
   own_pair=[{'requestId':upload,'role':'user','index':0,'eventId':0},selector(bottom_r,0)];prepare(c,own_pair)
   r,v,e=send(c,'保留图1我本人照片里的蓝色上衣，和图2这条商品裤子原样组合搭配，保持原图衣服颜色和款式，不用试穿，不重新检索或生成新衣服。',own_pair)
   if not images(v):
    pending=next((p for p in c.call('/photo-recognition/current') if p['status']=='NEEDS_CONFIRMATION'),None);assert pending,body(v)
    top=next(g for g in pending['result']['garments'] if g['category']=='TOP');fields=top['evidence']['confirmationFields'];assert set(fields)<={'COLOR','CATEGORY'}
    c.call('/photo-recognition/confirm',{'id':pending['id'],'revision':pending['revision'],'requestId':str(uuid.uuid4()),'garmentId':top['anchorId'],'mode':'CONFIRM_FIELDS','color':'BLUE' if 'COLOR' in fields else None,'category':'TOP' if 'CATEGORY' in fields else None,'fit':None,'pattern':None,'polygon':[]})
    retry=str(uuid.uuid4());v=c.wait(c.call('/actions/workflow',{'actionId':'MESSAGE_RETRY|'+r,'sourceRequestId':r},request_id=retry));r,v,e=record(c,retry,v);report['attributeConfirmationUsed']=True;save()
   verify(c,r,v,e,own=True);check('own_photo_and_catalog_quote_keep_the_correct_original');save_image(c,v,'own-and-catalog-board.png')
   if a.paid:
    r,v,e=send(c,'用图1本人原照片里的上衣配图2这条裤子，保持这两件原样，试穿到我身上，使用我刚上传的本人照片。',own_pair);verify(c,r,v,e,own=True,paid=True);assert len([x for x in e if x['kind']=='QUOTED_TRYON_SUBMITTED'])==1;check('explicit_multi_quote_tryon_submitted_once')
    until=time.monotonic()+420
    while time.monotonic()<until:
     event=next((ev for ev in c.call('/events') if ev.get('sourceRequestId')==r and ev['kind']=='IMAGE'),None)
     if event:(a.out/'multi-quote-tryon.png').write_bytes(c.call(event['imageUrl'].replace('/api/storefront',''),raw=True));check('explicit_multi_quote_tryon_delivered_image');break
     time.sleep(2)
    else:raise AssertionError('Multi-quote tryon image not delivered')
  check('completed')
 except BaseException as ex:report['error']=str(ex);save();raise
 finally:
  if other:
   try:other.close()
   except Exception:pass
  try:c.close()
  except Exception:pass
