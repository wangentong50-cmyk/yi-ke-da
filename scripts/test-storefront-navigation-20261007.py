"""Isolated member HTTP probe: board navigation, scoped feedback and non-blue companion recall."""
import importlib.util,json,pathlib,sys,time,uuid
ROOT=pathlib.Path(__file__).resolve().parents[1]
sys.stdout.reconfigure(encoding='utf8')
def module(name,file):
 spec=importlib.util.spec_from_file_location(name,ROOT/'scripts'/file);m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m);return m
h=module('nav_http','test-storefront-feedback.py');f=module('nav_fixture','showcase-test-fixtures.py')
report={'checks':{},'runtime':json.loads((ROOT/'target/runtime/preview-8092.metadata.json').read_text(encoding='utf-8-sig'))['JarSha256']}
out=ROOT/'target/storefront-navigation-live.json'
def note(name,**facts):
 report['checks'][name]={'pass':True,**facts};out.write_text(json.dumps(report,ensure_ascii=False,indent=2,default=str),encoding='utf8');print(name+'=PASS',flush=True)
def text(c,prompt):
 boundary='Nav'+uuid.uuid4().hex
 body=(f'--{boundary}\r\nContent-Disposition: form-data; name="text"\r\n\r\n{prompt}\r\n--{boundary}--\r\n').encode()
 return c.wait(c.call('/messages',body,content_type='multipart/form-data; boundary='+boundary))
def dbrows(sql,args):
 with f.database_module.database() as db,db.cursor() as cur:cur.execute(sql,args);return cur.fetchall()
try:
 with f.test_device() as token:
  c=h.Client(token)
  try:
   c.start(member=True);report['journey']=c.journey
   initial=c.message('TOPS');assert len(h.codes(initial))==6
   c.wait(c.call('/actions/select',{'action':h.attachments(initial)[0]['selectionAction']}))
   companions=c.workflow('FIND_COMPANION');original=h.codes(companions);assert original
   board=c.wait(c.call('/actions/select',{'action':h.attachments(companions)[0]['selectionAction']}))
   assert len(h.attachments(board))==1 and not h.attachments(board)[0].get('selectionAction')
   history=c.call('/outfit-history');image=history[0]['imageUrl'];anchor=dbrows('SELECT state_json FROM fashion_visual_guide_state WHERE journey_id=%s',(c.journey,))[0]['state_json']
   note('selected_complement_auto_board',count=len(original),actions=h.actions(board))
   paused=c.workflow('CANCEL_TRY_ON');assert h.codes(paused)==original,(h.codes(paused),original)
   assert c.call('/outfit-history')[0]['imageUrl']==image
   assert dbrows('SELECT state_json FROM fashion_visual_guide_state WHERE journey_id=%s',(c.journey,))[0]['state_json']==anchor
   note('postpone_replays_exact_batch_preserves_board_and_anchor',codes=original,actions=h.actions(paused))
   disliked=c.workflow('DISLIKE');assert h.codes(companions)[0] not in h.codes(disliked)
   feedback=dbrows('SELECT reasons_json,saved_long_term,preferences_json,outfit_context_key FROM storefront_candidate_feedback WHERE journey_id=%s ORDER BY created_at DESC LIMIT 1',(c.journey,))[0]
   assert json.loads(feedback['reasons_json'])==['NOT_MATCHING'] and not feedback['saved_long_term'] and not json.loads(feedback['preferences_json']),feedback
   note('whole_outfit_feedback_member_session_only',feedback=feedback,replacement=h.codes(disliked))
   gray=text(c,'保留刚才的上衣，给我搭配休闲裤，这次不要蓝色')
   codes=h.codes(gray);assert codes,gray
   products=dbrows("SELECT CONCAT('DATASET-',l.reference_code,'-',g.item_index) code,g.color_primary,g.category_code FROM fashion_reference_garments g JOIN fashion_reference_looks l ON l.id=g.reference_look_id WHERE CONCAT('DATASET-',l.reference_code,'-',g.item_index) IN ("+','.join(['%s']*len(codes))+')',codes)
   blue={'BLUE','NAVY','DARK_BLUE','LIGHT_BLUE','SKY_BLUE','BLUE_GRAY','DENIM_BLUE','ROYAL_BLUE','COBALT_BLUE','TEAL_BLUE'}
   assert len(products)==len(codes) and all(p['color_primary'] not in blue and p['category_code']=='BOTTOM' for p in products),products
   note('casual_bottoms_without_blue_shades',products=products)
   fresh=c.workflow('MORE_OPTIONS');freshcodes=h.codes(fresh);assert freshcodes and set(freshcodes).isdisjoint(codes),(codes,freshcodes)
   journals=dbrows("SELECT decision_kind,snapshot_json FROM fashion_recommendation_decisions WHERE journey_id=%s AND decision_kind IN ('VECTOR_RETRIEVAL','KNOWLEDGE_RETRIEVAL') ORDER BY created_at DESC LIMIT 2",(c.journey,))
   evidence={r['decision_kind']:json.loads(r['snapshot_json']) for r in journals}
   assert evidence['VECTOR_RETRIEVAL']['semanticAvailable'] and evidence['VECTOR_RETRIEVAL']['effectiveHits']>0,evidence
   assert evidence['KNOWLEDGE_RETRIEVAL']['status'] in ['RETRIEVED','CACHE_HIT'] and evidence['KNOWLEDGE_RETRIEVAL']['evidence'],evidence
   note('fresh_batch_different_vector_and_knowledge_evidence',codes=freshcodes,evidence=journals)
   # Explicit item colour feedback remains a separate, long-term member action.
   c.feedback('DISLIKE',action=h.attachments(fresh)[0]['selectionAction'])
   row=dbrows('SELECT saved_long_term,preferences_json FROM storefront_candidate_feedback WHERE journey_id=%s ORDER BY created_at DESC LIMIT 1',(c.journey,))[0]
   assert row['saved_long_term'] and json.loads(row['preferences_json']),row
   note('explicit_item_color_reason_still_saved_long_term',feedback=row)
  finally:c.close()
except Exception as error:
 report['error']=str(error);out.write_text(json.dumps(report,ensure_ascii=False,indent=2,default=str),encoding='utf8');raise
