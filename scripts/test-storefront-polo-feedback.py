"""Real isolated member acceptance: no rejected light POLO replay, confirmed layering, bounded variation."""
import importlib.util,json,pathlib,time,uuid
ROOT=pathlib.Path(__file__).resolve().parents[1]
spec=importlib.util.spec_from_file_location('h',ROOT/'scripts/test-storefront-feedback.py');h=importlib.util.module_from_spec(spec);spec.loader.exec_module(h)
c=h.Client();report={}
def note(k,v=True):
 report[k]=v;(ROOT/'target/polo-feedback-live-report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8');print(k+'=PASS',flush=True)
def text(value):
 boundary='PoloProbe'+uuid.uuid4().hex
 body=(f'--{boundary}\r\nContent-Disposition: form-data; name="text"\r\n\r\n{value}\r\n--{boundary}--\r\n').encode()
 return c.wait(c.call('/messages',body,content_type='multipart/form-data; boundary='+boundary))
try:
 c.start(member=True)
 initial=text('请帮我找几件适合现在武汉天气单穿的Polo衫')
 items=h.attachments(initial);assert items,'No weather-suitable initial POLO candidate'
 details=c.call('/candidate-details')
 light=[d for d in details if any(a['dimension']=='COLOR_TONE' and a['value']=='LIGHT' for a in d['attributes'])]
 assert light,'Expected at least one weather-compatible light POLO in this catalog'
 target=light[0]['action'];rejected=target['candidateId']
 feedback=c.wait(c.call('/candidate-feedback',{'mode':'DISLIKE','action':target,'reasons':['COLOR_TONE:LIGHT']}))
 assert rejected not in h.codes(feedback)
 after=c.call('/candidate-details')
 assert all(not any(a['dimension']=='COLOR_TONE' and a['value']=='LIGHT' for a in d['attributes']) for d in after)
 assert '已移除' in feedback['reply']['text']
 note('exhausted_replacement_removes_rejected_and_other_light_polos')
 profile=c.call('/preferences')['preferences']
 assert any(p['dimensionCode']=='COLOR_TONE' and p['valueCode']=='LIGHT' and p['scopeCode']=='POLO' and p['polarity']=='NEGATIVE' for p in profile)
 note('negative_polo_tone_saved_to_member_profile')
 alternatives=[a for a in feedback['actions'] if a['id'].startswith('VISUAL_APPROVE|') and '叠穿' in a['label']]
 assert alternatives,'Must ask before opening summer-only POLO as layering'
 approved=c.workflow(alternatives[0]['id']);assert h.attachments(approved)
 approvedDetails=c.call('/candidate-details')
 assert all(not any(a['dimension']=='COLOR_TONE' and a['value']=='LIGHT' for a in d['attributes']) for d in approvedDetails)
 assert all(any(a['dimension']=='COLOR' and not a['value'].startswith('UNKNOWN') for a in d['attributes']) for d in approvedDetails),'Unknown color cannot establish avoidance of light POLO'
 note('confirmed_layering_returns_real_non_light_polos',{'candidateCount':len(h.attachments(approved))})
 c.set_session(c.call('/journeys',{}))
 rounds=[]
 for n in range(4):
  recommended=c.message('TOPS');assert h.attachments(recommended)
  for d in c.call('/candidate-details'):
   assert d['action']['candidateId']!=rejected
   if 'Polo' in d['displayName'] or 'POLO' in d['displayName'].upper():
    assert not any(a['dimension']=='COLOR_TONE' and a['value']=='LIGHT' for a in d['attributes'])
  rounds.append(h.codes(recommended))
 assert len({tuple(sorted(r)) for r in rounds})>1,'Repeated requests must explore different qualified sets when alternatives exist'
 note('new_journey_keeps_polo_memory_and_repeated_requests_change_qualified_candidates',{'roundCount':len(rounds),'differentCandidateSets':len({tuple(sorted(r)) for r in rounds}),'counts':[len(r) for r in rounds]})
 print('POLO_FEEDBACK_ALL_PASS',flush=True)
except Exception as e:
 report['failure']=str(e);(ROOT/'target/polo-feedback-live-report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8');raise
finally:c.close()
