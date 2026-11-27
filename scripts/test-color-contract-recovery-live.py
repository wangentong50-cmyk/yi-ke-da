"""Isolated real-model color combinations and explicit original-message retry. No customer sessions or paid generation."""
import argparse,hashlib,importlib.util,json,pathlib,time,uuid,urllib.request
ROOT=pathlib.Path(__file__).resolve().parents[1]
p=argparse.ArgumentParser(description=__doc__);p.add_argument('--out',type=pathlib.Path,required=True);a=p.parse_args();a.out.mkdir(parents=True,exist_ok=True)
s=importlib.util.spec_from_file_location('m',ROOT/'scripts/test-search-contract-live-matrix.py');m=importlib.util.module_from_spec(s);s.loader.exec_module(m)
report={'usesCustomerSession':False,'paid':False,'checks':{},'steps':[]}
def save():(a.out/'report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2,default=str),encoding='utf-8')
def body(v):return v.get('reply') or v
def images(v):return body(v).get('attachments') or []
def actions(v):return v.get('actions') or body(v).get('actions') or []
def check(name,value=True):assert value,name;report['checks'][name]=True;save();print(name+'=PASS',flush=True)
def step(r,v):report['steps'].append({'request':r,'text':body(v).get('text',v.get('message','')),'images':len(images(v)),'actions':actions(v)});save();return r,v
def send(c,text,quote=None):r,v,_=m.send(c,text_value=text,quote=quote);return step(r,v)
def req(c,path,data):r=str(uuid.uuid4());return step(r,c.wait(c.call(path,data,request_id=r)))
def rows(sql,args):
 with m.fixtures.database_module.database() as db,db.cursor() as cur:cur.execute(sql,args);return cur.fetchall()
def page(c,img):
 action=img['selectionAction'];r=rows('SELECT options_json FROM fashion_external_outfit_pages WHERE scoped_user_id=(SELECT scoped_user_id FROM storefront_journeys WHERE id=%s) AND recommendation_id=%s',(c.journey,action['recommendationId']));assert r,'Candidate page missing';return next(o for o in json.loads(r[0]['options_json']) if o['rank']==action['ordinal'])
def task(c,r):
 value=rows("SELECT JSON_EXTRACT(progress_json,'$.internalGarmentTask') task FROM storefront_web_request WHERE journey_id=%s AND request_id=%s",(c.journey,r));assert value and value[0]['task'],'No server-bound task';return json.loads(value[0]['task'])
def tone(color):
 if color.startswith('LIGHT_') or color in {'WHITE','OFF_WHITE','CREAM','IVORY','LIGHT_GREY'}:return 'LIGHT'
 if color.startswith('DARK_') or color in {'BLACK','NAVY','CHARCOAL'}:return 'DARK'
 return ''
def verify(c,r,v,top,expected=None,or_group=False,exclude=False):
 assert images(v),'No outfits: '+body(v).get('text','');events=m.audit(c,r);(a.out/(r+'.json')).write_text(json.dumps(events,ensure_ascii=False,indent=2,default=str),encoding='utf-8')
 t=task(c,r);colors=t['conditions']['colors'];targets=[]
 if expected:assert any(x['matchScope']==expected[0] and x['value']==expected[1] and x['operation']=='INCLUDE' for x in colors),(expected,colors)
 if or_group:
  groups={x['anyOfGroup'] for x in colors if x['anyOfGroup']};assert any(sum(x['anyOfGroup']==g for x in colors)>=2 for g in groups),colors
 if exclude:assert any(x['operation']=='EXCLUDE' and x['value']=='BLACK' for x in colors),colors
 for img in images(v):
  option=page(c,img);assert next(g for g in option['garments'] if g['role']=='TOP')['candidateCode']==top,'Original top changed'
  pants=next(g for g in option['garments'] if g['role']=='BOTTOM');ref,index=pants['candidateCode'][8:].rsplit('-',1)
  g=rows('SELECT g.color_primary,g.length_code FROM fashion_reference_garments g JOIN fashion_reference_looks l ON l.id=g.reference_look_id WHERE l.reference_code=%s AND g.item_index=%s',(ref,int(index)))[0];assert g['length_code']=='FULL_LENGTH',g
  if expected and expected[0]=='TONE':assert tone(g['color_primary'])==expected[1],g
  if exclude:assert g['color_primary']!='BLACK',g
  targets.append(g)
 if or_group:assert any(g['color_primary']=='BLACK' for g in targets) and any(tone(g['color_primary'])=='LIGHT' for g in targets),targets
 state=c.call('/requests/'+r);assert 'internalPlanningRetry' not in json.dumps(state.get('progress'))
 return targets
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
  r,v=send(c,'从外部目录推荐一套蓝色上衣配白色长裤，只要一套，不用我自己的衣服，不要试穿。');assert images(v),'Initial outfit missing'
  original=page(c,images(v)[0]);top=next(g for g in original['garments'] if g['role']=='TOP')['candidateCode'];report['originalTop']=top;save()
  board,b=req(c,'/actions/select',{'action':images(v)[0]['selectionAction']})
  if not images(b):
   until=time.monotonic()+180
   while time.monotonic()<until:
    state=c.call('/actions/board-state')
    if state.get('state')=='COMPLETE':board=state['requestId'];b=c.wait(state);break
    time.sleep(1)
  assert images(b),'Board missing';selector={'requestId':board,'role':'assistant','index':0};q=c.call('/image-quotes/prepare',selector);report['quoteKind']=q['kind'];save()
  cases=[
   ('light','呃，这个图片里面的搭配挺好看的，就是能不能把这个上衣看看能不能再换一个其他的裤子，换一个浅色的长裤。不用试穿。',('TONE','LIGHT'),False,False),
   ('dark','保留这张图里的原上衣，裤子改为深色长裤，取消之前的浅色要求，不用试穿。',('TONE','DARK'),False,False),
   ('shade','保留图中原上衣，裤子颜色改为浅灰色长裤，取消之前深色要求，不用试穿。',('SHADE','LIGHT_GRAY'),False,False),
   ('family','保留图中原上衣，裤子改为蓝色系长裤，取消之前的浅灰要求，不用试穿。',('FAMILY','BLUE'),False,False),
   ('either-tone','保留图中原上衣，裤子改为黑色或者浅色长裤，两种都看看，取消之前蓝色系要求，不用试穿。',None,True,False),
   ('exclude','保留图中原上衣，只找浅色长裤，不要黑色裤子，取消之前的黑色任选要求，不用试穿。',('TONE','LIGHT'),False,True),
  ]
  sources={}
  for name,text,expected,group,exclude in cases:
   r,v=send(c,text,selector);targets=verify(c,r,v,top,expected,group,exclude);report.setdefault('actualTargets',{})[name]=targets;sources[name]=r;check(name)
  # Simulates an exhausted planner at the persistence boundary, using only this isolated account.
  # The production gateway fault-injection tests separately prove when this marker is issued.
  source=sources['light'];failed=str(uuid.uuid4());original_row=rows('SELECT payload_json FROM storefront_web_request WHERE journey_id=%s AND request_id=%s',(c.journey,source))[0];payload=original_row['payload_json'];action='MESSAGE_RETRY|'+failed
  response=json.dumps({'kind':'TEXT','text':'隔离规划失败夹具，保留原要求','attachments':[],'actions':[{'id':action,'label':'按原要求重试'}]},ensure_ascii=False)
  with m.fixtures.database_module.database() as db,db.cursor() as cur:
   cur.execute("INSERT INTO storefront_web_request(journey_id,request_id,request_kind,request_hash,status,payload_json,http_status,response_json,progress_json) VALUES(%s,%s,'MESSAGE',%s,'COMPLETE',%s,200,%s,%s)",(c.journey,failed,hashlib.sha256(payload.encode()).hexdigest(),payload,response,json.dumps({'internalPlanningRetry':True,'internalPlanningRetryRoot':failed})));db.commit()
  report['retryFixture']='isolated seeded post-planning-failure row, not a naturally failing provider call';save()
  retry,value=req(c,'/actions/workflow',{'actionId':action,'sourceRequestId':failed});verify(c,retry,value,top,('TONE','LIGHT'));check('retry_returns_browser_workflow_envelope',bool(value.get('reply')))
  events=m.audit(c,retry);check('same_durable_raw_request_and_quote_restored',any(e['kind']=='MESSAGE_RETRY_RESUMED' and e['details'].get('samePayload') for e in events))
  try:req(c,'/actions/workflow',{'actionId':'MESSAGE_RETRY|'+sources['exclude'],'sourceRequestId':sources['exclude']});raise AssertionError('Unmarked successful request was replayed')
  except AssertionError as error:assert 'STALE_MESSAGE_RETRY' in str(error),error
  check('unmarked_request_cannot_be_replayed')
  paid=rows("SELECT COUNT(*) n FROM image_channel_jobs WHERE JSON_UNQUOTE(JSON_EXTRACT(payload_json,'$.journey'))=%s",(c.journey,))[0]['n'];check('no_paid_tasks',paid==0);check('completed')
 except BaseException as error:report['error']=str(error);save();raise
 finally:
  try:c.end()
  except Exception:pass
