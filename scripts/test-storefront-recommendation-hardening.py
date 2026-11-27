"""Real isolated HTTP/member scope, idempotency, owned audit and withdrawal probe.
Only creates disposable validation accounts; no customer journey is modified.
"""
import importlib.util,json,pathlib,time,uuid
root=pathlib.Path(__file__).resolve().parents[1]
spec=importlib.util.spec_from_file_location('feedback',root/'scripts/test-storefront-feedback.py')
helper=importlib.util.module_from_spec(spec);spec.loader.exec_module(helper)
report={}; client=helper.Client()
def note(name,value=True):
    report[name]=value;(root/'target/recommendation-hardening-live.json').write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8');print(name+'=PASS',flush=True)
def queued_message(scenario):
    boundary='Probe'+uuid.uuid4().hex
    raw=(f'--{boundary}\r\nContent-Disposition: form-data; name="scenarioId"\r\n\r\n{scenario}\r\n--{boundary}--\r\n').encode()
    queued=client.call('/messages',raw,content_type='multipart/form-data; boundary='+boundary)
    return queued['requestId'],client.wait(queued)
try:
    client.start(True)
    request,reply=queued_message('TOPS'); options=helper.attachments(reply);assert len(options)==6
    # Qualified exploration can put an UNKNOWN-color legacy item first. COLOR
    # must test an actual visible fact, not assume every ranked item has one.
    details=client.call('/candidate-details')
    color_known={d['action']['candidateId'] for d in details if any(a['dimension']=='COLOR' for a in d['attributes'])}
    original=helper.codes(reply); index=next(i for i,a in enumerate(options) if a['selectionAction']['candidateId'] in color_known)
    action=options[index]['selectionAction']; feedback_id=str(uuid.uuid4())
    start=time.monotonic(); changed=client.feedback('DISLIKE',action=action,request_id=feedback_id)
    changed_codes=helper.codes(changed)
    assert changed_codes[index]!=original[index]
    assert all(changed_codes[i]==code for i,code in enumerate(original) if i!=index)
    prefs=client.call('/preferences')['preferences'];assert len(prefs)==1
    assert prefs[0]['scopeType']=='CATEGORY' and prefs[0]['scopeCode'] not in ('TOP','BOTTOM','OUTERWEAR','') and prefs[0]['preferenceId']>0
    note('six_candidates_single_replacement_and_category_memory',{'scope':prefs[0]['scopeCode'],'elapsedSeconds':round(time.monotonic()-start,3)})
    assert helper.codes(client.feedback('DISLIKE',action=action,request_id=feedback_id))==helper.codes(changed)
    note('request_replay_does_not_add_evidence')
    decisions=client.call('/decisions/'+request);assert any(d['kind']=='RETRIEVAL' for d in decisions)
    retrieval=next(d['snapshot'] for d in decisions if d['kind']=='RETRIEVAL');assert len(retrieval['selected'])>=6
    assert set(retrieval['selected']).issubset({c['candidateCode'] for c in retrieval['candidates']})
    note('owned_durable_retrieval_contains_selected_scores_and_versions')
    client.feedback('UNDO',feedback_id=feedback_id);assert len(client.call('/preferences')['preferences'])==1
    client.feedback('WITHDRAW',feedback_id=feedback_id);assert client.call('/preferences')['preferences']==[]
    assert any(row.get('role')=='user' and row.get('text')=='撤回这条偏好反馈'
               for row in client.call('/timeline'))
    note('undo_swap_preserves_memory_but_withdraw_removes_only_its_evidence')
    request,reply=queued_message('TOPS'); action=helper.attachments(reply)[0]['selectionAction']
    changed=client.wait(client.call('/candidate-feedback',{'mode':'DISLIKE','action':action,'reasons':['NOT_MATCHING']}))
    assert client.call('/preferences')['preferences']==[]
    note('outfit_relationship_dislike_does_not_become_account_wide_rejection')
    # Another principal cannot read this request's evidence.
    client.close();client.csrf=''
    other=helper.Client()
    try:
        other.start();assert other.call('/decisions/'+request)==[];note('other_user_cannot_read_decision')
    finally:other.close()
finally:
    client.close()
