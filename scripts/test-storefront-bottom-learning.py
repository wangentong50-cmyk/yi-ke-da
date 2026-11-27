"""Real bottom-only fitting plus weak TRY_ON evidence; public fixture, isolated member."""
import importlib.util,json,pathlib,time,uuid,hashlib
ROOT=pathlib.Path(__file__).resolve().parents[1]
spec=importlib.util.spec_from_file_location('h',ROOT/'scripts/test-storefront-feedback.py');h=importlib.util.module_from_spec(spec);spec.loader.exec_module(h)
c=h.Client();report={}
def note(name,value=True):
 report[name]=value;(ROOT/'target/guide-bottom-learning-live-report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8');print(name+'=PASS',flush=True)
def send(text='',image=False):
 boundary='Bottom'+uuid.uuid4().hex;parts=[]
 if text:parts.append((f'--{boundary}\r\nContent-Disposition: form-data; name="text"\r\n\r\n{text}\r\n').encode())
 if image:parts.append((f'--{boundary}\r\nContent-Disposition: form-data; name="images"; filename="public-person.jpg"\r\nContent-Type: image/jpeg\r\n\r\n').encode()+(ROOT/'target/kiosk-public-person.jpg').read_bytes()+b'\r\n')
 parts.append(f'--{boundary}--\r\n'.encode());return c.wait(c.call('/messages',b''.join(parts),content_type='multipart/form-data; boundary='+boundary))
try:
 c.start(member=True);r=c.message('BOTTOMS');options=h.attachments(r);assert len(options)==6
 selected=c.wait(c.call('/actions/select',{'action':options[0]['selectionAction']}));assert selected['accepted']
 waiting=c.workflow('TRY_ON_SINGLE');assert '全身照' in waiting.get('reply',waiting).get('text','')
 consent=c.call('/journeys/'+c.journey+'/photo-consent');c.call('/journeys/'+c.journey+'/photo-consent',{'consentVersion':consent['consentVersion'],'granted':True})
 cursor=max([e['id'] for e in c.call('/events')]+[0]);submitted=send(image=True)
 insights=c.call('/journey-insights');evidence=[e for e in insights['events'] if e['kind']=='TRY_ON']
 report['photo_ready']=insights['state']['photoReady']
 report['submission_text']=submitted.get('reply',submitted).get('text','')
 assert evidence and all(not e['savedLongTerm'] and e['strength']=='WEAK' for e in evidence),'Try-on was not accepted; photoReady='+str(report['photo_ready'])+'; reply='+report['submission_text']
 assert not c.call('/preferences')['preferences'];note('actual_tryon_start_records_weak_current_journey_fact_without_long_term_taste')
 end=time.monotonic()+600;event=None
 while time.monotonic()<end:
  for e in c.call('/events?after='+str(cursor)):
   if e['kind']=='TEXT':raise AssertionError(e['text'])
   if e['kind']=='IMAGE':event=e;break
  if event:break
  time.sleep(2)
 assert event,'Bottom fitting did not return image'
 pixels=c.call(event['imageUrl'].removeprefix('/api/storefront'),raw=True);assert len(pixels)>10000
 (ROOT/'target/guide-single-bottom.png').write_bytes(pixels)
 assert any(a['id']=='FIND_COMPANION' and '上衣' in a['label'] for a in event['actions']);note('real_bottom_fitting_audited_and_returned_with_top_matching_action')
 before_tasks={d['facts']['taskId'] for d in c.call('/journey-insights')['decisions'] if 'taskId' in d['facts']}
 reuse=send('只把刚才这条裤子穿到我身上，上面的衣服保留');assert h.attachments(reuse)
 reused_url=h.attachments(reuse)[0]['dataUrl'];reused_pixels=c.call(reused_url.removeprefix('/api/storefront'),raw=True)
 assert hashlib.sha256(reused_pixels).digest()==hashlib.sha256(pixels).digest(),'Repeated fitting returned a different image'
 after=c.call('/journey-insights');after_tasks={d['facts']['taskId'] for d in after['decisions'] if 'taskId' in d['facts']}
 assert before_tasks==after_tasks,'Repeated fitting created a new image task'
 assert len([e for e in after['events'] if e['kind']=='TRY_ON'])==len(evidence),'Cached fitting recorded a new accepted trial'
 note('natural_single_bottom_intent_reuses_exact_generated_result',{'sameImageSha256':hashlib.sha256(pixels).hexdigest(),'newTaskCount':0})
 c.set_session(c.call('/journeys',{}));assert not c.call('/journey-insights')['events'];note('new_journey_does_not_inherit_trial_as_preference')
except Exception as failure:
 report['failure']=str(failure);(ROOT/'target/guide-bottom-learning-live-report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8');raise
finally:c.close()
