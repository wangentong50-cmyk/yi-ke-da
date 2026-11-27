"""Owned HTTP checks for learning, journey projection, CSRF, retraction and account rotation."""
import importlib.util,json,pathlib,time,uuid,urllib.request,urllib.error
ROOT=pathlib.Path(__file__).resolve().parents[1]
s=importlib.util.spec_from_file_location('feedback_probe',ROOT/'scripts/test-storefront-feedback.py');h=importlib.util.module_from_spec(s);s.loader.exec_module(h)
client=h.Client();report={}
def note(key,value=True):
 report[key]=value;(ROOT/'target/guide-learning-live-report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8');print(key+'=PASS',flush=True)
def expect_status(path,status,body=None,method=None,csrf=True):
 headers={'X-Storefront-Request-ID':str(uuid.uuid4()),'Content-Type':'application/json'}
 if csrf:headers['X-Storefront-CSRF']=client.csrf
 req=urllib.request.Request(h.BASE+path,None if body is None else json.dumps(body).encode(),headers,method=method or ('POST' if body is not None else 'GET'))
 try:
  client.opener.open(req,timeout=30)
 except urllib.error.HTTPError as e:
  assert e.code==status,(path,e.code,status);return
 raise AssertionError('Expected denied request: '+path)
try:
 client.start(member=True)
 first=client.message('TOPS');options=h.attachments(first);assert len(options)==6
 action=options[0]['selectionAction'];rid=str(uuid.uuid4())
 baseline=client.call('/journey-insights');assert baseline['state']['currentCandidateCount']==6 and not baseline['events']
 assert not baseline['policy']['tryOnMeansLike'] and baseline['state']['version']=='journey-projection-v1'
 note('owned_read_projection_has_current_state_and_policy')
 assert client.call('/learning-events',{'kind':'VIEW','action':action},request_id=rid)['recorded']
 assert not client.call('/learning-events',{'kind':'VIEW','action':action},request_id=rid)['recorded']
 viewed=client.call('/journey-insights')['events'];assert len(viewed)==1 and viewed[0]['strength']=='WEAK' and not viewed[0]['savedLongTerm']
 assert not client.call('/preferences')['preferences'];note('view_is_idempotent_and_never_creates_long_term_preferences')
 expect_status('/learning-events',400,{'kind':'SELECT','action':action})
 expect_status('/learning-events',403,{'kind':'VIEW','action':action},csrf=False)
 forged=dict(action,candidateId='DATASET-not-owned-999')
 expect_status('/learning-events',409,{'kind':'VIEW','action':forged})
 note('client_cannot_forge_server_actions_or_unshown_items_and_csrf_is_required')
 like_id=str(uuid.uuid4());client.call('/learning-events',{'kind':'LIKE','action':action},request_id=like_id)
 selected=client.wait(client.call('/actions/select',{'action':action}))
 assert selected['accepted'];view=client.call('/journey-insights')
 assert any(e['kind']=='SELECT' and not e['savedLongTerm'] for e in view['events'])
 assert any(e['kind']=='LIKE' and e['savedLongTerm'] for e in view['events'])
 assert view['state']['phase']=='ANCHOR_SELECTED' and view['state']['selectedItems'][0]['candidateCode']==action['candidateId']
 assert not client.call('/preferences')['preferences'];note('server_selection_is_weak_and_explicit_like_is_exact_item_only')
 feedback_id=str(uuid.uuid4());client.feedback('DISLIKE',action=options[1]['selectionAction'],request_id=feedback_id)
 view=client.call('/journey-insights');assert any(e['feedbackId']==feedback_id and e['savedLongTerm'] for e in view['explicitFeedback'])
 assert all('preferenceLabels' in e for e in view['explicitFeedback']);note('confirmed_negative_evidence_has_readable_labels')
 client.set_session(client.call('/journeys',{}));after=client.call('/journey-insights')
 assert not any(e['kind']=='VIEW' or e['kind']=='SELECT' for e in after['events'])
 assert any(e['eventId']==like_id for e in after['events']);assert any(e['feedbackId']==feedback_id for e in after['explicitFeedback'])
 assert after['state']['shownCount']==0 and not after['state']['photoAvailable']
 note('new_journey_preserves_explicit_member_evidence_and_discards_weak_learning_and_old_assets')
 client.call('/learning-events/'+like_id,method='DELETE');client.call('/feedback-evidence/'+feedback_id,method='DELETE')
 retracted=client.call('/journey-insights');assert not any(e['active'] for e in retracted['events'])
 assert not any(e['active'] for e in retracted['explicitFeedback']);assert not client.call('/preferences')['preferences']
 note('old_member_feedback_is_retractable_from_new_journey_without_deleting_other_evidence')
 client.close();client.start(member=False);guest=client.message('BOTTOMS');ga=h.attachments(guest)[0]['selectionAction']
 guest_id=str(uuid.uuid4());client.call('/learning-events',{'kind':'LIKE','action':ga},request_id=guest_id)
 gv=client.call('/journey-insights');assert len(gv['events'])==1 and not gv['events'][0]['savedLongTerm']
 expect_status('/learning-events/'+like_id,404,method='DELETE');expect_status('/feedback-evidence/'+feedback_id,404,method='DELETE')
 note('next_guest_cannot_read_or_retract_previous_member_evidence')
 inputs=[]
 for decision in gv['decisions']:
  if decision['kind']=='RANKING_POLICY':
   for full in client.call('/decisions/'+decision['requestId']):
    if full['kind']=='RANKING_POLICY':inputs.append(full['snapshot']['rankingInput'])
 (ROOT/'target/guide-ranking-inputs.json').write_text(json.dumps(inputs,ensure_ascii=False,indent=2),encoding='utf-8')
 client.close();client.start(member=False);assert not client.call('/journey-insights')['events'];note('guest_rotation_isolates_persisted_session_learning')
 print('GUIDE_LEARNING_ALL_PASS',flush=True)
finally:client.close()
