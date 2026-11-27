"""Real member conversational feedback on an isolated validation device; no secret output."""
import importlib.util,json,pathlib,secrets,time,uuid
ROOT=pathlib.Path(__file__).resolve().parents[1]
spec=importlib.util.spec_from_file_location('feedback',ROOT/'scripts/test-storefront-feedback.py')
h=importlib.util.module_from_spec(spec);spec.loader.exec_module(h)
client=h.Client()
try:
 client.start()
 session=client.call('/members/register',{'loginName':'spoken_probe_'+uuid.uuid4().hex[:12],'password':secrets.token_urlsafe(24),'displayName':'口语反馈验收'})
 client.set_session(session)
 first=client.message('BOTTOMS');original=h.codes(first);assert len(original)==6
 details=client.call('/candidate-details');known={d['action']['candidateId']:next((a['value'] for a in d['attributes'] if a['dimension']=='COLOR'),None) for d in details}
 rank,item=next((n,a) for n,a in enumerate(h.attachments(first)) if known.get(a['selectionAction']['candidateId']))
 color=known[item['selectionAction']['candidateId']]
 boundary='Probe'+uuid.uuid4().hex
 prompt=f'第{rank+1}件裤子的颜色我不喜欢，请只换这一件，其他候选保留。'
 body=(f'--{boundary}\r\nContent-Disposition: form-data; name="text"\r\n\r\n{prompt}\r\n--{boundary}--\r\n').encode()
 queued=client.call('/messages',body,content_type='multipart/form-data; boundary='+boundary)
 result=client.wait(queued);updated=h.codes(result)
 assert len(updated)==6 and updated[rank]!=original[rank] and all(updated[n]==original[n] for n in range(6) if n!=rank),result.get('text',result.get('reply',{}).get('text',''))
 prefs=client.call('/preferences')['preferences'];assert any(p['dimensionCode']=='COLOR' and p['valueCode']==color and p['polarity']=='NEGATIVE' and p['scopeType']=='CATEGORY' for p in prefs)
 report={'spoken_current_candidate_replaces_only_one':True,'explicit_color_rejection_is_category_scoped_member_memory':True}
 (ROOT/'target/four-visual-spoken-feedback-report.json').write_text(json.dumps(report,indent=2),encoding='utf-8')
 print('spoken_current_candidate_and_long_term_memory=PASS')
finally:
 client.close()
