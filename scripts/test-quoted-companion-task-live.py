"""Real model/search/board task acceptance on an isolated account. Optional paid result-image round trip."""
import argparse,base64,importlib.util,json,pathlib,time,uuid
ROOT=pathlib.Path(__file__).resolve().parents[1]
p=argparse.ArgumentParser(description=__doc__);p.add_argument('--out',type=pathlib.Path,required=True);p.add_argument('--paid',action='store_true');p.add_argument('--exhaust',action='store_true');p.add_argument('--restart-marker',type=pathlib.Path);p.add_argument('--fixture',type=pathlib.Path,default=ROOT/'target/kiosk-public-person.jpg');a=p.parse_args();a.out.mkdir(parents=True,exist_ok=True)
s=importlib.util.spec_from_file_location('matrix',ROOT/'scripts/test-search-contract-live-matrix.py');m=importlib.util.module_from_spec(s);s.loader.exec_module(m)
report={'usesCustomerSession':False,'checks':{},'steps':[],'paid':a.paid}
def save():(a.out/'report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2,default=str),encoding='utf-8')
def body(v):return v.get('reply') or v
def images(v):return body(v).get('attachments') or []
def text(v):return body(v).get('text') or v.get('message','')
def actions(v):return v.get('actions') or v.get('nextActions') or body(v).get('actions') or []
def check(k,v=True):assert v,k;report['checks'][k]=True;save();print(k+'=PASS',flush=True)
def step(r,v):report['steps'].append({'request':r,'text':text(v),'images':len(images(v)),'actions':actions(v)});save();return r,v
def send(c,**kw):
 r,v,_=m.send(c,**kw);step(r,v)
 retry=next((x for x in actions(v) if x['id'].startswith('GARMENT_RETRY|')),None)
 if not images(v) and retry:
  audit(c,r);r,v=req(c,'/actions/workflow',{'actionId':retry['id'],'sourceRequestId':r});check('typed_explicit_retry_preserves_validated_task')
 elif not images(v) and 'AI 暂时没有响应' in text(v):
  audit(c,r);time.sleep(5);r,v,_=m.send(c,**kw);step(r,v);report['simulatedManualProviderRetry']=True;save()
 return r,v
def req(c,path,data):r=str(uuid.uuid4());return step(r,c.wait(c.call(path,data,request_id=r)))
def rows(sql,args):
 with m.fixtures.database_module.database() as db,db.cursor() as cur:cur.execute(sql,args);return cur.fetchall()
def page(c,image):
 action=image['selectionAction'];found=rows('SELECT options_json FROM fashion_external_outfit_pages WHERE scoped_user_id=(SELECT scoped_user_id FROM storefront_journeys WHERE id=%s) AND recommendation_id=%s',(c.journey,action['recommendationId']));assert found,'No durable candidate page'
 options=json.loads(found[0]['options_json']);return [o for o in options if o['rank']==action['ordinal']][0]
def audit(c,r):
 value=m.audit(c,r);(a.out/(r+'.json')).write_text(json.dumps(value,ensure_ascii=False,indent=2,default=str),encoding='utf-8');return value
def verify(c,r,v,role,code):
 assert images(v),'No outfits: '+text(v)
 for image in images(v):
  option=page(c,image);assert next(g for g in option['garments'] if g['role']==role)['candidateCode']==code,(role,code,option)
 events=audit(c,r);assert not any(e['kind']=='QUOTED_TRYON_SUBMITTED' for e in events),'Plain search submitted paid fitting'
 state=c.call('/requests/'+r);assert 'internalGarmentTask' not in json.dumps(state.get('progress')),'Internal task leaked in public progress'
 check(r+'_exact_'+role.lower())
 return events
def board(c,image):
 r,v=req(c,'/actions/select',{'action':image['selectionAction']})
 if images(v) and any(x['id'] in {'TRY_ON','TRY_ON_PHOTO'} for x in actions(v)):return r,v
 until=time.monotonic()+180
 while time.monotonic()<until:
  state=c.call('/actions/board-state')
  if state.get('state')=='COMPLETE':
   value=c.wait(state)
   if images(value):return step(state['requestId'],value)
  time.sleep(1)
 raise AssertionError('Selection did not produce a real board')
def quoted(c,r,event=None):
 selector={'requestId':r,'role':'assistant','index':0}
 if event:selector['eventId']=event
 view=c.call('/image-quotes/prepare',selector);report['quoteKind']=view['kind'];save();return selector
def workflow(c,action,source):
 prepared=c.call('/actions/prepare',{'actionId':action,'sourceRequestId':source});assert not prepared['confirmationRequired'],prepared
 return req(c,'/actions/workflow',{'actionId':action,'sourceRequestId':source,'contextToken':prepared['contextToken'],'confirmHistorical':False})
def result_image(c,source):
 until=time.monotonic()+600
 while time.monotonic()<until:
  for event in c.call('/events'):
   if event.get('sourceRequestId')!=source:continue
   if event['kind']=='IMAGE':
    pixels=c.call(event['imageUrl'].replace('/api/storefront',''),raw=True);(a.out/'tryon-result.png').write_bytes(pixels);return event
   assert '图片任务未完成' not in event.get('text',''),event.get('text')
  time.sleep(2)
 raise AssertionError('Try-on image did not complete')
with m.fixtures.test_device() as token:
 c=m.h.Client(token)
 try:
  c.start(member=True);report['journey']=c.journey;save()
  consent=c.call('/journeys/'+c.journey+'/photo-consent');c.call('/journeys/'+c.journey+'/photo-consent',{'consentVersion':consent['consentVersion'],'granted':True})
  if a.paid:
   send(c,image=a.fixture,purpose='REPLACE_PERSON')
  r,v=send(c,text_value='从外部目录推荐一套蓝色上衣配白色长裤，只要一套，不用我自己的衣服，不要试穿。')
  assert images(v),'Initial catalog outfit missing: '+text(v);initial=page(c,images(v)[0]);top=next(g for g in initial['garments'] if g['role']=='TOP');bottom=next(g for g in initial['garments'] if g['role']=='BOTTOM');report['originalGarments']=initial['garments'];save()
  bid,b=board(c,images(v)[0]);selector=quoted(c,bid)
  if a.paid:
   fit,reply=workflow(c,'TRY_ON',bid);event=result_image(c,fit);selector=quoted(c,fit,event['id']);check('real_result_image_quote',report['quoteKind']=='RESULT_IMAGE')
  r,v=send(c,text_value='这个蓝色上衣很喜欢。帮我搭配一条黑色长裤，保留原上衣，不用试穿。',quote=selector)
  events=verify(c,r,v,'TOP',top['candidateCode']);check('dedicated_companion_tool_executed',any(e['kind']=='TASK_DELIVERY_CHECK' for e in events));check('has_source_bound_batch_button',any(x['id'].startswith('GARMENT_MORE|') for x in actions(v)))
  if a.restart_marker:
   a.restart_marker.with_suffix('.ready').write_text(json.dumps({'journey':c.journey,'request':r}),encoding='utf-8');until=time.monotonic()+600
   while not a.restart_marker.exists():
    assert time.monotonic()<until,'Restart continuation was not released';time.sleep(1)
   check('continued_after_restart')
  first_pants={next(g for g in page(c,x)['garments'] if g['role']=='BOTTOM')['candidateCode'] for x in images(v)}
  choice=next(x for x in actions(v) if x['id'].startswith('GARMENT_MORE|'));r2,v2=req(c,'/actions/workflow',{'actionId':choice['id'],'sourceRequestId':r})
  if images(v2):verify(c,r2,v2,'TOP',top['candidateCode'])
  else:
   choice=next(x for x in actions(v2) if x['id'].startswith('GARMENT_REVIEW|'));r3,v3=req(c,'/actions/workflow',{'actionId':choice['id'],'sourceRequestId':r2});verify(c,r3,v3,'TOP',top['candidateCode']);v2=v3;r2=r3
  check('button_keeps_fixed_garment_and_constraints')
  if a.exhaust:
   source=r2;value=v2;seen=set(first_pants)
   for _ in range(16):
    if not images(value):break
    new={next(g for g in page(c,x)['garments'] if g['role']=='BOTTOM')['candidateCode'] for x in images(value)}
    assert not seen.intersection(new),'A previous batch reappeared before allowing seen items';seen.update(new)
    choice=next(x for x in actions(value) if x['id'].startswith('GARMENT_MORE|'));source,value=req(c,'/actions/workflow',{'actionId':choice['id'],'sourceRequestId':source})
   else:raise AssertionError('Unexpectedly more than 16 black-pants batches')
   choice=next(x for x in actions(value) if x['id'].startswith('GARMENT_REVIEW|'));source,value=req(c,'/actions/workflow',{'actionId':choice['id'],'sourceRequestId':source});verify(c,source,value,'TOP',top['candidateCode']);check('cumulative_seen_exclusion_and_explicit_include_seen')
  r,v=send(c,text_value='继续保留同一件上衣，裤子换成灰色或者棕色，两种颜色都看看，必须是长裤，不要短裤。不用试穿。')
  events=verify(c,r,v,'TOP',top['candidateCode']);bound=[e['details'] for e in events if e['kind']=='TASK_BOUND'];assert bound,'Missing task handoff';targets=bound[-1]['requested'];check('refinement_keeps_full_length',any(p['attribute']=='LENGTH' and p['value']=='FULL_LENGTH' for g in targets for p in g['predicates']))
  stored=rows("SELECT JSON_EXTRACT(progress_json,'$.internalGarmentTask') task FROM storefront_web_request WHERE journey_id=%s AND request_id=%s",(c.journey,r));task=json.loads(stored[0]['task']);colors=task['conditions']['colors'];groups={x.get('anyOfGroup') for x in colors if x.get('anyOfGroup')};check('refinement_keeps_color_or',bool(groups) and any(x['value'] in {'GRAY','LIGHT_GRAY','DARK_GRAY'} for x in colors) and any(x['value']=='BROWN' for x in colors))
  r,v=send(c,text_value='这次保留图中这条白色长裤，只给它重新找一件浅色上衣，不用试穿。',quote=selector);verify(c,r,v,'BOTTOM',bottom['candidateCode']);check('switch_retained_slot_with_explicit_quote')
  selected,reply=board(c,images(v)[0]);check('new_candidate_selection_and_board',bool(images(reply)));audit(c,selected)
  r,v=send(c,text_value='现在单独找一件红色T恤，不用保留前面的衣物和搭配，不用试穿。');assert images(v),'Independent new search missing: '+text(v)
  state=rows("SELECT JSON_EXTRACT(state_json,'$.garmentTask') task FROM fashion_visual_guide_state WHERE journey_id=%s",(c.journey,));check('independent_search_clears_old_task',not state or state[0]['task'] is None or state[0]['task']=='null')
  check('completed')
 except BaseException as exc:report['error']=str(exc);save();raise
 finally:
  try:c.close()
  except Exception:pass
