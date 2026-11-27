"""Isolated blue-catalog-pants -> original-photo top -> unrestricted pants -> selection acceptance."""
import argparse,importlib.util,json,pathlib,time,uuid,urllib.request
ROOT=pathlib.Path(__file__).resolve().parents[1]
p=argparse.ArgumentParser(description=__doc__);p.add_argument('--out',type=pathlib.Path,required=True);p.add_argument('--fixture',type=pathlib.Path,default=ROOT/'target/kiosk-public-person.jpg');p.add_argument('--confirm-color',default='',help='Known fixture color, submitted as a simulated user reply only if asked');p.add_argument('--recheck',action='store_true',help='Re-establish blue after confirmation and test the direct source switch and task retry');a=p.parse_args();a.out.mkdir(parents=True,exist_ok=True)
s=importlib.util.spec_from_file_location('m',ROOT/'scripts/test-search-contract-live-matrix.py');m=importlib.util.module_from_spec(s);s.loader.exec_module(m)
report={'usesCustomerSession':False,'steps':[],'checks':{},'fixture':a.fixture.name}
def save():(a.out/'report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2,default=str),encoding='utf-8')
def body(v):return v.get('reply') or v
def images(v):return body(v).get('attachments') or []
def actions(v):return v.get('actions') or v.get('nextActions') or body(v).get('actions') or []
def record(r,v):report['steps'].append({'request':r,'text':body(v).get('text',v.get('message','')),'images':len(images(v)),'actions':actions(v)});save();return r,v
def send(c,**kw):r,v,_=m.send(c,**kw);return record(r,v)
def req(c,path,data):r=str(uuid.uuid4());return record(r,c.wait(c.call(path,data,request_id=r)))
def check(name,value=True):assert value,name;report['checks'][name]=True;save();print(name+'=PASS',flush=True)
def rows(sql,args):
 with m.fixtures.database_module.database() as db,db.cursor() as cur:cur.execute(sql,args);return cur.fetchall()
def audit(c,r):
 events=m.audit(c,r);(a.out/(r+'.json')).write_text(json.dumps(events,ensure_ascii=False,indent=2,default=str),encoding='utf-8');return events
ready=time.monotonic()+30
while True:
 try:
  with urllib.request.urlopen(m.h.BASE.split('/api/')[0]+'/actuator/health',timeout=3) as response:assert json.load(response)['status']=='UP'
  break
 except Exception:
  if time.monotonic()>=ready:raise
  time.sleep(1)
with m.fixtures.test_device() as token:
 c=m.h.Client(token)
 try:
  c.start(member=True);report['journey']=c.journey;save();consent=c.call('/journeys/'+c.journey+'/photo-consent');c.call('/journeys/'+c.journey+'/photo-consent',{'consentVersion':consent['consentVersion'],'granted':True})
  send(c,image=a.fixture,purpose='REPLACE_PERSON')
  until=time.monotonic()+150;observation=None
  while time.monotonic()<until:
   data=rows('SELECT observation_id,status,result_json FROM storefront_photo_observations WHERE journey_id=%s ORDER BY uploaded_at DESC LIMIT 1',(c.journey,))
   if data and data[0]['status'] not in {'QUEUED','RUNNING'}:observation=data[0];break
   time.sleep(1)
  assert observation and observation['status'] in {'READY','NEEDS_CONFIRMATION'},observation
  report['observation']={'id':observation['observation_id'],'status':observation['status']};check('original_photo_observed')
  blue,v=send(c,text_value='帮我从外部目录找几条蓝色长裤，只找单品，不用试穿。');assert images(v),'Initial blue pants missing'
  req(c,'/actions/select',{'action':images(v)[0]['selectionAction']})
  state=rows("SELECT JSON_EXTRACT(state_json,'$.query.color') color FROM fashion_visual_guide_state WHERE journey_id=%s",(c.journey,));check('previous_catalog_blue_condition_persisted',bool(state) and json.loads(state[0]['color'])=='BLUE')
  r,v=send(c,text_value='算了，你用我自己的上衣配一个裤子');events=audit(c,r)
  if not images(v) and '颜色' in body(v).get('text','') and a.confirm_color:
   report['fixtureColorConfirmedBySimulatedUser']=a.confirm_color;save();r,v=send(c,text_value='上衣是'+a.confirm_color+'，继续用原照片里的这件上衣配裤子，裤子颜色不限。');events=audit(c,r)
  assert images(v),'No own-top companions: '+body(v).get('text','')
  bound=[e['details'] for e in events if e['kind']=='TASK_BOUND'];assert bound and any(g['scope']=='TEMPORARY_UPLOAD' and g['role']=='TOP' for g in bound[-1]['preserved']),bound
  check('own_original_top_bound_instead_of_catalog_clothes')
  frames=[e['details'] for e in events if e['kind']=='DELIVERY_SNAPSHOT_BOUND'];assert frames and frames[-1]['query'].get('color','')=='',frames
  check('old_blue_condition_not_reintroduced_at_delivery');check('real_candidates_reached_browser',len(images(v))>0)
  check('no_delivery_or_service_failure',not any(e['kind'] in {'MESSAGE_EXECUTION_FAILED','DELIVERY_REJECTED'} for e in events))
  if a.recheck:
   warm_reference=next(g for g in bound[-1]['preserved'] if g['role']=='TOP')['origin']['referenceId']
   blue2,blue_result=send(c,text_value='现在单独从外部目录找蓝色长裤，不保留之前搭配，只找单品，不用试穿。');assert images(blue_result),'Blue recheck setup missing'
   req(c,'/actions/select',{'action':images(blue_result)[0]['selectionAction']})
   state=rows("SELECT JSON_EXTRACT(state_json,'$.query.color') color FROM fashion_visual_guide_state WHERE journey_id=%s",(c.journey,));check('blue_condition_reestablished_after_photo_confirmation',bool(state) and json.loads(state[0]['color'])=='BLUE')
   r,v=send(c,text_value='算了，你用我自己的上衣配一个裤子');events=audit(c,r);assert images(v),'Direct source switch failed after prior confirmation: '+body(v).get('text','')
   bound=[e['details'] for e in events if e['kind']=='TASK_BOUND'];assert bound and next(g for g in bound[-1]['preserved'] if g['role']=='TOP')['origin']['referenceId']==warm_reference,'Previously confirmed original top changed'
   frames=[e['details'] for e in events if e['kind']=='DELIVERY_SNAPSHOT_BOUND'];check('direct_scope_switch_uses_new_empty_color_sheet',bool(frames) and frames[-1]['query'].get('color','')=='')
   check('direct_scope_switch_does_not_ask_color_again',not any(e['kind'] in {'MESSAGE_EXECUTION_FAILED','DELIVERY_REJECTED'} for e in events))
  source=r
  report['deliveredCandidateIds']=[x['selectionAction'].get('candidateId') for x in images(v)];save()
  assert all(x.get('selectionAction') for x in images(v)),'Returned candidates cannot be selected';check('all_returned_candidates_selectable')
  selected,reply=req(c,'/actions/select',{'action':images(v)[0]['selectionAction']});audit(c,selected);check('candidate_selection_accepted',reply.get('accepted',True))
  if not images(reply):
   until=time.monotonic()+180
   while time.monotonic()<until:
    state=c.call('/actions/board-state')
    if state.get('state')=='COMPLETE':reply=c.wait(state);record(state['requestId'],reply);break
    if state.get('state') in {'FAILED','UNAVAILABLE'}:report['boardStatus']=state.get('state');save();break
    time.sleep(1)
  check('own_top_and_selected_pants_board_returned',bool(images(reply)))
  if a.recheck:
   saved=rows("SELECT JSON_EXTRACT(progress_json,'$.internalGarmentTask') task FROM storefront_web_request WHERE journey_id=%s AND request_id=%s",(c.journey,source));t=json.loads(saved[0]['task']);retry,value=req(c,'/actions/workflow',{'actionId':'GARMENT_RETRY|'+source+'|'+str(t['revision']),'sourceRequestId':source});assert images(value),'Task retry returned no boards'
   for img in images(value):
    action=img['selectionAction'];page=rows('SELECT options_json FROM fashion_external_outfit_pages WHERE scoped_user_id=%s AND recommendation_id=%s',(t['user'],action['recommendationId']))[0];option=next(o for o in json.loads(page['options_json']) if o['rank']==action['ordinal']);assert next(g for g in option['garments'] if g['role']=='TOP')['origin']['referenceId']==warm_reference,'Retry changed original top'
   check('source_bound_retry_returns_real_boards_with_same_own_top')
  check('previous_results_still_in_timeline',any(t.get('requestId')==blue and t.get('role')=='assistant' and t.get('attachments') for t in c.call('/timeline')))
  check('no_paid_tryon',not any(e['kind'] in {'QUOTED_TRYON_SUBMITTED','TRY_ON_SUBMITTED'} for e in events));check('completed')
 except BaseException as error:report['error']=str(error);save();raise
 finally:
  try:c.end()
  except Exception:pass
