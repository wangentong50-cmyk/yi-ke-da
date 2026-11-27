"""Isolated real model/weather/MySQL/OSS acceptance; never changes customer journeys.
Uses the existing dedicated validation device. Outputs no cookies, credentials or signed URLs.
"""
import importlib.util,json,pathlib,secrets,time,uuid
ROOT=pathlib.Path(__file__).resolve().parents[1]
spec=importlib.util.spec_from_file_location('feedback',ROOT/'scripts/test-storefront-feedback.py')
h=importlib.util.module_from_spec(spec);spec.loader.exec_module(h)
report={};client=h.Client()
def note(name,value=True):
 report[name]=value;(ROOT/'target/four-visual-live-report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8');print(name+'=PASS',flush=True)
def message(text='',scenario=''):
 boundary='Probe'+uuid.uuid4().hex;parts=[]
 for key,value in [('text',text),('scenarioId',scenario)]:
  if value:parts.append(f'--{boundary}\r\nContent-Disposition: form-data; name="{key}"\r\n\r\n{value}\r\n')
 raw=(''.join(parts)+f'--{boundary}--\r\n').encode();request=client.call('/messages',raw,content_type='multipart/form-data; boundary='+boundary)
 start=time.monotonic();result=client.wait(request);return request['requestId'],result,round(time.monotonic()-start,3)
def text(r):return r.get('reply',r).get('text',r.get('message',''))
def choose_matching_result(r):
 if h.attachments(r):return r
 actions=r.get('actions',r.get('reply',{}).get('actions',[]))
 # Only an explicitly proposed wear-role exception is accepted in this test.
 layered=next((a for a in actions if '叠穿' in a['label']),None)
 if layered:return client.workflow(layered['id'])
 raise AssertionError('Exact request produced no candidates and no wear-role proposal: '+text(r))
try:
 client.start()
 first_id,first,seconds=message(scenario='TOPS');assert len(h.attachments(first))==6,text(first)
 assert first.get('text') and first.get('attachments'), 'MESSAGE response must render directly in the web chat'
 evidence=client.call('/decisions/'+first_id)
 guide=next(d['snapshot'] for d in evidence if d['kind']=='GUIDE_CONSTRAINTS')
 assert guide['weather']['city']=='武汉' and isinstance(guide['weather']['temperature'],int)
 assert guide['weather']['sourceReportTime'];note('real_wuhan_snapshot_and_six_candidates',{'seconds':seconds,'temperature':guide['weather']['temperature']})
 details=client.call('/candidate-details');assert any(any(a['dimension']=='FABRIC_APPEARANCE' for a in d['attributes']) for d in details)
 assert not any(a['dimension']=='MATERIAL' for d in details for a in d['attributes']);note('four_dimensions_visible_fabric_not_composition')
 initial=h.codes(first)
 verified={d['action']['candidateId'] for d in details if any(a['dimension']=='COLOR' for a in d['attributes'])}
 rank,attachment=next((n,a) for n,a in enumerate(h.attachments(first)) if a['selectionAction']['candidateId'] in verified)
 action=attachment['selectionAction'];feedback_id=str(uuid.uuid4())
 changed=client.feedback('DISLIKE',action=action,request_id=feedback_id)
 updated=h.codes(changed);assert len(updated)==len(initial) and updated[rank]!=initial[rank] and all(updated[n]==initial[n] for n in range(len(initial)) if n!=rank)
 assert client.call('/recommendation-context')['profileCount']==0;note('guest_single_same_category_replacement_session_only')
 # Register without ending guest: only this exact authenticated journey can be offered.
 name='visual_probe_'+uuid.uuid4().hex[:12];password=secrets.token_urlsafe(24)
 session=client.call('/members/register',{'loginName':name,'password':password,'displayName':'四维验收账号'});client.set_session(session)
 offers=client.call('/guest-feedback/offer');assert len(offers)==1
 assert client.call('/preferences')['preferences']==[]
 claimed=client.call('/guest-feedback/claim',{'ticket':offers[0]['ticket']});assert claimed['claimed']>=1
 assert client.call('/guest-feedback/claim',{'ticket':offers[0]['ticket']})['claimed']==0
 assert client.call('/preferences')['preferences'];note('guest_explicit_claim_exact_journey_and_idempotency')
 # New exact subtype with a clear negative statement must persist scoped membership memory.
 negative_id,negative,_=message('帮我找Polo衫，我不喜欢白色的Polo，其他颜色都可以。是为夏天准备的，不用按现在天气。')
 prefs=client.call('/preferences')['preferences'];white=next((p for p in prefs if p['scopeCode']=='POLO' and p['dimensionCode']=='COLOR' and p['valueCode']=='WHITE' and p['polarity']=='NEGATIVE'),None)
 assert white,{'reply':text(negative),'semantics':[d['snapshot'] for d in client.call('/decisions/'+negative_id) if d['kind']=='GUIDE_SEMANTICS']};note('spoken_negative_scoped_to_polo_and_durable')
 _,demand,_=message('这次我要白色Polo衫，先按夏天备货来选，白色是明确要求。')
 demand=choose_matching_result(demand);assert h.attachments(demand)
 assert '之前' in text(demand) and '不太喜欢' in text(demand),text(demand)
 assert any(p['scopeCode']=='POLO' and p['valueCode']=='WHITE' and p['polarity']=='NEGATIVE' for p in client.call('/preferences')['preferences']);note('l0_search_first_question_nonblocking_no_automatic_rewrite')
 _,soft,_=message('不是特殊场合，是日常也愿意考虑白色Polo，只是一般不喜欢，不需要完全排除。')
 assert '一般不喜欢' in text(soft),text(soft)
 prefs=client.call('/preferences')['preferences'];assert any(p['scopeCode']=='POLO' and p['valueCode']=='WHITE' and '仅降权' in p['label'] for p in prefs)
 changes=client.call('/preference-changes');assert changes
 request_id=str(uuid.uuid4());payload={'id':str(changes[0]['id']),'requestId':request_id}
 client.call('/preference-changes/revert',payload);client.call('/preference-changes/revert',payload);note('ordinary_request_softens_and_reversible_replay_safe')
 _,again,_=message('帮我再检索一次白色Polo衫，按夏天选，白色是明确要求。')
 assert h.attachments(choose_matching_result(again)),text(again)
 specific_id,specific,_=message('只是工作通勤的时候需要白色Polo，其他时候仍然不喜欢白色Polo。')
 assert '场合' in text(specific) and any(p['scopeCode']=='POLO' and p['valueCode']=='WHITE' and '场景例外：COMMUTE' in p['label'] for p in client.call('/preferences')['preferences']),{'reply':text(specific),'semantics':[d['snapshot'] for d in client.call('/decisions/'+specific_id) if d['kind']=='GUIDE_SEMANTICS']}
 change=client.call('/preference-changes')[0];client.call('/preference-changes/revert',{'id':str(change['id']),'requestId':str(uuid.uuid4())});note('specific_occasion_keeps_dislike_with_scoped_exception')
 _,again,_=message('帮我再检索一次白色Polo衫，按夏天选，白色是明确要求。')
 assert h.attachments(choose_matching_result(again)),text(again)
 _,changed_mind,_=message('我改主意了，以后不再排除白色Polo，撤掉之前对白色Polo的不喜欢。')
 assert any(p['scopeCode']=='POLO' and p['valueCode']=='WHITE' and '被新声明替代' in p['label'] for p in client.call('/preferences')['preferences']),text(changed_mind)
 change=client.call('/preference-changes')[0];client.call('/preference-changes/revert',{'id':str(change['id']),'requestId':str(uuid.uuid4())});note('changed_mind_supersedes_old_exclusion_history_retained')
 missing_id,missing,_=message('我要一件紫色Polo衫，准备夏天穿；颜色和款式都要满足，没有完全匹配先和我商量。')
 assert not h.attachments(missing),text(missing)
 options=missing.get('actions',missing.get('reply',{}).get('actions',[]));assert options and all(a['id'].startswith('VISUAL_APPROVE|') for a in options),{'reply':text(missing),'actions':options,'semantics':[d['snapshot'] for d in client.call('/decisions/'+missing_id) if d['kind']=='GUIDE_SEMANTICS']}
 accepted=client.workflow(options[0]['id']);assert h.attachments(accepted) and '本次调整' in text(accepted);note('no_exact_match_proposes_real_specific_change_then_retrieves')
 old=options[0]['id']
 _,new,_=message('新需求：我要找黑色衬衫，给秋天穿，不再找Polo。')
 try:client.workflow(old);raise AssertionError('Old proposal should be rejected')
 except AssertionError as e:assert '409' in str(e),str(e)
 note('old_approval_cannot_change_new_query')
 _,physical,_=message('我要纯棉、不扎人的衬衫，必须保证面料成分和触感。')
 assert not h.attachments(physical) and '无法从当前图片库核实' in text(physical);note('physical_property_not_fabricated')
 _,fresh,_=message(scenario='TOPS')
 selected=client.call('/actions/select',{'action':h.attachments(fresh)[0]['selectionAction']});companions=client.wait(selected)
 assert h.attachments(companions),text(companions)
 observations=[d['snapshot'] for d in client.call('/decisions/'+selected['requestId']) if d['kind']=='WEATHER_CONTEXT']
 assert observations and observations[0]['city']=='武汉';note('auto_companion_retrieval_keeps_validated_weather_context')
finally:
 client.close()
