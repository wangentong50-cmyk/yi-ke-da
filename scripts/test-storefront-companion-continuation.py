"""Isolated real LLM + owned catalog continuation. Does not send customer photos or submit try-on."""
import importlib.util,json,pathlib,time,uuid
ROOT=pathlib.Path(__file__).resolve().parents[1]
def module(name,file):
 s=importlib.util.spec_from_file_location(name,ROOT/'scripts'/file);m=importlib.util.module_from_spec(s);s.loader.exec_module(m);return m
h=module('helper','test-storefront-feedback.py');dbhelper=module('dbhelper','fashion-evaluation-workbench.py');c=h.Client();report={}
def note(key,value=True):
 report[key]=value;(ROOT/'target/companion-continuation-live-report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8');print(key+'=PASS',flush=True)
def text(value):
 boundary='Continuation'+uuid.uuid4().hex
 body=(f'--{boundary}\r\nContent-Disposition: form-data; name="text"\r\n\r\n{value}\r\n--{boundary}--\r\n').encode()
 return c.wait(c.call('/messages',body,content_type='multipart/form-data; boundary='+boundary))
def choose(reply,n=0):return c.wait(c.call('/actions/select',{'action':h.attachments(reply)[n]['selectionAction']}))
def facts(codes):
 if not codes:return []
 with dbhelper.database() as db,db.cursor() as cur:
  cur.execute("SELECT CONCAT('DATASET-',l.reference_code,'-',g.item_index) AS code,g.category_code,g.sub_category_code,g.color_primary FROM fashion_reference_garments g JOIN fashion_reference_looks l ON l.id=g.reference_look_id WHERE CONCAT('DATASET-',l.reference_code,'-',g.item_index) IN ("+','.join(['%s']*len(codes))+')',codes)
  return cur.fetchall()
def anchor():
 with dbhelper.database() as db,db.cursor() as cur:
  cur.execute("SELECT s.anchor_candidate_code FROM fashion_external_selection_contexts s JOIN app_users u ON u.id=s.app_user_id JOIN storefront_journeys j ON j.scoped_user_id=u.external_user_id WHERE j.id=%s AND s.state='ANCHOR_SELECTED' ORDER BY s.updated_at DESC LIMIT 1",(c.journey,));return cur.fetchone()['anchor_candidate_code']
def semantics():
 with dbhelper.database() as db,db.cursor() as cur:
  cur.execute("SELECT snapshot_json FROM fashion_recommendation_decisions WHERE journey_id=%s AND decision_kind='GUIDE_SEMANTICS' ORDER BY created_at DESC LIMIT 1",(c.journey,));return json.loads(cur.fetchone()['snapshot_json'])
try:
 c.start(member=True);initial=c.message('TOPS');assert h.attachments(initial)
 kept=h.codes(initial)[0];choose(initial);assert anchor()==kept
 first=text('我想再加个裤子');assert h.attachments(first),first.get('text')
 assert semantics()['action']=='COMPANION_SEARCH'
 assert all(f['category_code']=='BOTTOM' for f in facts(h.codes(first)))
 assert all(a['selectionAction']['type']=='EXTERNAL_COMPANION' for a in h.attachments(first))
 assert anchor()==kept;note('natural_add_pants_keeps_top_and_returns_real_companions',{'count':len(h.attachments(first))})
 second=text('上衣不动，裤子再换一批');assert semantics()['action']=='COMPANION_SEARCH'
 assert not set(h.codes(first))&set(h.codes(second));assert anchor()==kept
 note('natural_refresh_excludes_all_previous_candidates',{'count':len(h.attachments(second))})
 source=second if h.attachments(second) else first
 board=choose(source);assert any(a.get('selectionRank',0)==0 for a in h.attachments(board)),board
 assert anchor()==kept;note('companion_selection_automatically_composes_exact_pair')
 third=c.workflow('MORE_OPTIONS');assert not(set(h.codes(first))|set(h.codes(second)))&set(h.codes(third));assert anchor()==kept
 note('refresh_button_uses_same_anchor_and_excludes_all_shown',{'count':len(h.attachments(third))})
 blue=text('保留上衣，只找蓝色的裤子，其他颜色不要');assert semantics()['action']=='COMPANION_SEARCH'
 assert all(f['color_primary']=='BLUE' for f in facts(h.codes(blue)));assert anchor()==kept
 note('explicit_color_never_returns_wrong_color',{'count':len(h.attachments(blue))})
 exhausted=text('上衣保留，颜色改成紫色，裤子必须是条纹图案');assert semantics()['action']=='COMPANION_SEARCH'
 assert all(f['color_primary']=='PURPLE' for f in facts(h.codes(exhausted)))
 if not h.attachments(exhausted):
  assert any(a['id'].startswith('VISUAL_REVIEW|') for a in exhausted['actions'])
  assert '之前' in exhausted['text'];assert anchor()==kept
 note('insufficient_pool_keeps_anchor_and_asks_before_reuse',{'count':len(h.attachments(exhausted))})
 c.set_session(c.call('/journeys',{}));bottoms=c.message('BOTTOMS');choose(bottoms);keptBottom=anchor()
 tops=text('这条裤子保留，再给我配几件上衣');assert semantics()['action']=='COMPANION_SEARCH';assert h.attachments(tops)
 assert all(f['category_code']=='TOP' for f in facts(h.codes(tops)));assert anchor()==keptBottom
 note('reverse_matching_keeps_bottom_and_returns_tops',{'count':len(h.attachments(tops))})
 print('COMPANION_CONTINUATION_ALL_PASS',flush=True)
finally:c.close()
