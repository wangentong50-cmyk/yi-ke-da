"""Owned member HTTP proof for shared RAG/constraints. Public catalog only, no generation."""
import importlib.util,json,pathlib,sys,uuid
ROOT=pathlib.Path(__file__).resolve().parents[1]
sys.stdout.reconfigure(encoding='utf-8')
def module(name,file):
 s=importlib.util.spec_from_file_location(name,ROOT/'scripts'/file);m=importlib.util.module_from_spec(s);s.loader.exec_module(m);return m
h=module('kh','test-storefront-feedback.py');fixtures=module('kf','showcase-test-fixtures.py')
report={'checks':{}}
def save(): (ROOT/'target/knowledge-storefront-live.json').write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8')
def note(key,**data):report['checks'][key]={'pass':True,**data};save();print(key+'=PASS',flush=True)
with fixtures.test_device() as token:
 c=h.Client(token)
 def text(value):
  boundary='Knowledge'+uuid.uuid4().hex
  body=(f'--{boundary}\r\nContent-Disposition: form-data; name="text"\r\n\r\n{value}\r\n--{boundary}--\r\n').encode()
  return c.wait(c.call('/messages',body,content_type='multipart/form-data; boundary='+boundary))
 def choose(reply):return c.wait(c.call('/actions/select',{'action':h.attachments(reply)[0]['selectionAction']}))
 def dbfacts(reply):
  ids=h.codes(reply)
  with fixtures.database_module.database() as db,db.cursor() as cur:
   cur.execute('SELECT state_json FROM fashion_visual_guide_state WHERE journey_id=%s',(c.journey,));state=json.loads(cur.fetchone()['state_json'])
   if not ids:return state,[]
   cur.execute("SELECT CONCAT('DATASET-',l.reference_code,'-',g.item_index) code,g.category_code,g.sub_category_code,g.color_primary FROM fashion_reference_garments g JOIN fashion_reference_looks l ON l.id=g.reference_look_id WHERE CONCAT('DATASET-',l.reference_code,'-',g.item_index) IN ("+','.join(['%s']*len(ids))+')',ids)
   items=cur.fetchall()
   for item in items:
    if item['sub_category_code']=='POLO_SHIRT':item['sub_category_code']='POLO'
   return state,items
 def evidence():
  with fixtures.database_module.database() as db,db.cursor() as cur:
   cur.execute("SELECT request_id,snapshot_json FROM fashion_recommendation_decisions WHERE journey_id=%s AND decision_kind='KNOWLEDGE_RETRIEVAL' ORDER BY created_at DESC LIMIT 1",(c.journey,));row=cur.fetchone();assert row
   found=json.loads(row['snapshot_json']);assert found['evidence'] and found['status'] in {'RETRIEVED','CACHE_HIT'},found
   cur.execute("SELECT snapshot_json FROM fashion_recommendation_decisions WHERE journey_id=%s AND request_id=%s AND decision_kind='EXPERT_COLLABORATION' ORDER BY created_at DESC LIMIT 1",(c.journey,row['request_id']));expert=cur.fetchone();assert expert
   result=json.loads(expert['snapshot_json'])['result'];assert result['modelCalls']>0,result
   projected=c.call('/journey-insights')['decisions']
   assert any(d['kind']=='KNOWLEDGE_RETRIEVAL' and d['facts'].get('corpusHash')==found['corpusHash'] and d['facts'].get('evidence') for d in projected),projected
   return {'knowledge':found,'expertStatus':result['status'],'modelCalls':result['modelCalls']}
 try:
  c.start(member=True);report['journeys']=[c.journey]
  initial=c.message('TOPS');assert h.attachments(initial);top=h.codes(initial)[0];choose(initial)
  pants=text('保留刚才的上衣，帮我找日常休闲搭配的裤子')
  state,items=dbfacts(pants);assert h.attachments(pants) and state['anchorCode']==top and all(i['category_code']=='BOTTOM' for i in items),(state,items)
  note('keep_top_rag_bottom',count=len(items),**evidence())
  old=set(h.codes(pants));fresh=c.workflow('MORE_OPTIONS');state,items=dbfacts(fresh)
  assert state['anchorCode']==top and not old.intersection(h.codes(fresh));assert items
  note('same_anchor_new_bottom_batch',count=len(items),**evidence())
  c.set_session(c.call('/journeys',{}));report['journeys'].append(c.journey)
  initial=c.message('BOTTOMS');assert h.attachments(initial);bottom=h.codes(initial)[0];choose(initial)
  tops=text('这条裤子保留，帮我配日常休闲的上衣')
  state,items=dbfacts(tops);assert h.attachments(tops) and state['anchorCode']==bottom and all(i['category_code']=='TOP' for i in items),(state,items)
  note('keep_bottom_rag_top',count=len(items),**evidence())
  c.set_session(c.call('/journeys',{}));report['journeys'].append(c.journey)
  text('我不喜欢浅色的POLO衫，请帮我找其他颜色的POLO')
  stored=c.call('/preferences')['preferences'];assert any(p['scopeCode']=='POLO' and p['dimensionCode']=='COLOR_TONE' and p['valueCode']=='LIGHT' and p['polarity']=='NEGATIVE' for p in stored),stored
  reply=text('日常休闲，给我推荐POLO衫或者衬衫，颜色按我的喜好来')
  state,items=dbfacts(reply);assert items and set(state['query']['categories'])=={'POLO','SHIRT'},(state,items)
  light={'WHITE','OFF_WHITE','CREAM','IVORY','LIGHT_GRAY','LIGHT_GREY','LIGHT_BLUE','LIGHT_PINK'}
  assert all(i['sub_category_code']!='POLO' or i['color_primary'] not in light for i in items),items
  old=set(h.codes(reply));fresh=c.workflow('MORE_OPTIONS');newstate,newitems=dbfacts(fresh)
  assert newitems and newstate['query']==state['query'] and not old.intersection(h.codes(fresh)),(state,newstate,newitems)
  assert all(i['sub_category_code']!='POLO' or i['color_primary'] not in light for i in newitems),newitems
  note('member_negative_refresh_with_rag',count=len(newitems),**evidence())
  save();print('KNOWLEDGE_STOREFRONT_ALL_PASS',flush=True)
 finally:c.close()
