"""Real HTTP priority regression: retain top/photo, refresh six pants, owned expert diagnostics.
Dedicated validation guest + existing public photo. No virtual try-on or long-term feedback writes.
"""
import importlib.util,json,pathlib,time,uuid
ROOT=pathlib.Path(__file__).resolve().parents[1]
def module(name,file):
 spec=importlib.util.spec_from_file_location(name,ROOT/'scripts'/file);m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m);return m
h=module('expert_http_helper','test-storefront-feedback.py');p=module('expert_photo_helper','test-storefront-photo-guide.py');d=module('expert_db_helper','fashion-evaluation-workbench.py')
c=h.Client();report={}
def note(key,value=True):
 report[key]=value;(ROOT/'target/storefront-expert-live-report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8');print(key+'=PASS',flush=True)
def text(value):
 boundary='Expert'+uuid.uuid4().hex
 body=(f'--{boundary}\r\nContent-Disposition: form-data; name="text"\r\n\r\n{value}\r\n--{boundary}--\r\n').encode()
 return c.wait(c.call('/messages',body,content_type='multipart/form-data; boundary='+boundary))
def anchor():
 with d.database() as db,db.cursor() as cur:
  cur.execute("SELECT s.anchor_candidate_code,s.anchor_image_asset_id,s.anchor_image_asset_version FROM fashion_external_selection_contexts s JOIN app_users u ON u.id=s.app_user_id JOIN storefront_journeys j ON j.scoped_user_id=u.external_user_id WHERE j.id=%s AND s.state='ANCHOR_SELECTED' ORDER BY s.updated_at DESC LIMIT 1",(c.journey,));return cur.fetchone()
def categories(codes):
 with d.database() as db,db.cursor() as cur:
  cur.execute("SELECT g.category_code FROM fashion_reference_garments g JOIN fashion_reference_looks l ON l.id=g.reference_look_id WHERE CONCAT('DATASET-',l.reference_code,'-',g.item_index) IN ("+','.join(['%s']*len(codes))+')',codes);return [r['category_code'] for r in cur.fetchall()]
try:
 c.start();consent=c.call('/journeys/'+c.journey+'/photo-consent');c.call('/journeys/'+c.journey+'/photo-consent',{'consentVersion':consent['consentVersion'],'granted':True})
 body,kind=p.photo_form();draft=c.call('/photo-drafts',body,content_type=kind)
 until=time.monotonic()+180
 while time.monotonic()<until:
  current=c.call('/photo-drafts/'+draft['id'])
  if current['state']=='COMPLETE':break
  assert current['state'] not in ('UNKNOWN','ABANDONED'),current;time.sleep(.5)
 else:raise AssertionError('Public photo draft timed out')
 c.wait({'requestId':draft['id']});photo=c.call('/person-photo');assert photo['available'] and photo['readyForTryOn'];note('real_photo_ready_before_recommendation')
 initial=c.message('TOPS');assert len(h.attachments(initial))==6
 c.wait(c.call('/actions/select',{'action':h.attachments(initial)[0]['selectionAction']}));kept=anchor();assert kept and kept['anchor_candidate_code']==h.codes(initial)[0]
 first=text('保留刚选好的上衣，我只想重新推荐一批适合通勤的裤子，比较一下颜色协调和版型比例')
 assert len(h.attachments(first))==6,first.get('text');assert set(categories(h.codes(first)))=={'BOTTOM'}
 assert anchor()==kept;assert c.call('/person-photo')==photo;note('semantic_request_returns_six_real_pants_keeps_top_and_photo')
 second=text('上衣和照片都保留，裤子再换一批，不要刚才已经给我看过的')
 assert len(h.attachments(second))==6,second.get('text');assert not set(h.codes(first))&set(h.codes(second));assert anchor()==kept;assert c.call('/person-photo')==photo
 note('natural_refresh_six_unseen_pants_without_reupload_or_anchor_change')
 third=c.workflow('MORE_OPTIONS');assert not(set(h.codes(first))|set(h.codes(second)))&set(h.codes(third));assert anchor()==kept;assert c.call('/person-photo')==photo
 note('refresh_button_uses_identical_retained_context',{'count':len(h.attachments(third))})
 diagnostics=c.call('/journey-insights');collaboration=[r for r in diagnostics['decisions'] if r['kind']=='EXPERT_COLLABORATION']
 assert collaboration;assert all(r['facts']['result']['modelCalls']==0 for r in collaboration)
 assert all(r['facts']['result']['mode'] in ('DIRECT','DETERMINISTIC_CHILDREN') for r in collaboration)
 note('owned_diagnostics_show_zero_default_expert_model_calls',{'records':len(collaboration),'statuses':[r['facts']['result']['status'] for r in collaboration]})
 constrained=text('保留这件上衣，裤子只要蓝色，其他颜色不要')
 assert anchor()==kept;assert c.call('/person-photo')==photo
 with d.database() as db,db.cursor() as cur:
  codes=h.codes(constrained)
  if codes:
   cur.execute("SELECT g.color_primary FROM fashion_reference_garments g JOIN fashion_reference_looks l ON l.id=g.reference_look_id WHERE CONCAT('DATASET-',l.reference_code,'-',g.item_index) IN ("+','.join(['%s']*len(codes))+')',codes);assert all(r['color_primary']=='BLUE' for r in cur.fetchall())
 note('hard_color_constraint_retains_top_photo_and_never_returns_wrong_color',{'count':len(h.attachments(constrained))})
 report['humanQualityReviewed']=False;note('all_priority_checks_complete')
finally:c.close()
