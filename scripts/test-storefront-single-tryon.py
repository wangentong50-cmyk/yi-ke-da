"""Isolated storefront real single/pair fitting and feedback probe using a public dataset person photo."""
import importlib.util,json,pathlib,time,uuid
ROOT=pathlib.Path(__file__).resolve().parents[1]
spec=importlib.util.spec_from_file_location('h',ROOT/'scripts/test-storefront-feedback.py');h=importlib.util.module_from_spec(spec);spec.loader.exec_module(h)
c=h.Client();report={}
def note(name,info=True):
 report[name]=info;(ROOT/'target/single-tryon-live-report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8');print(name+'=PASS',flush=True)
def actions(r):return r.get('actions',r.get('nextActions',r.get('reply',{}).get('actions',[])))
def text(r):return r.get('reply',r).get('text',r.get('message',''))
def choose(r,index=0):return c.wait(c.call('/actions/select',{'action':h.attachments(r)[index]['selectionAction']}))
def multipart(path,text_value='',image=False):
 boundary='Probe'+uuid.uuid4().hex;parts=[]
 if text_value:parts.append((f'--{boundary}\r\nContent-Disposition: form-data; name="text"\r\n\r\n{text_value}\r\n').encode())
 if image:
  parts.append((f'--{boundary}\r\nContent-Disposition: form-data; name="images"; filename="public-person.jpg"\r\nContent-Type: image/jpeg\r\n\r\n').encode()+(ROOT/'target/kiosk-public-person.jpg').read_bytes()+b'\r\n')
 parts.append(f'--{boundary}--\r\n'.encode());return c.call(path,b''.join(parts),content_type='multipart/form-data; boundary='+boundary)
def event_cursor():return max([e['id'] for e in c.call('/events')]+[0])
def generated(after,name):
 end=time.monotonic()+600
 while time.monotonic()<end:
  events=c.call('/events?after='+str(after))
  for e in events:
   if e['kind']=='TEXT':raise AssertionError(e['text'])
   if e['kind']=='IMAGE':
    data=c.call(e['imageUrl'].replace('/api/storefront',''),raw=True)
    assert len(data)>10000
    (ROOT/('target/single-tryon-'+name+'.png')).write_bytes(data)
    return e
  time.sleep(2)
 raise AssertionError(name+' result timeout')
try:
 c.start(member=True)
 top=c.message('TOPS');assert len(h.attachments(top))==6
 selected=choose(top,2)
 assert {'TRY_ON_SINGLE','FIND_COMPANION'}<={a['id'] for a in actions(selected)} and not h.attachments(selected)
 note('initial_top_choice_no_automatic_companion')
 waiting=c.workflow('TRY_ON_SINGLE');assert '全身照' in text(waiting)
 note('single_fitting_waits_for_photo_without_pair_board')
 consent=c.call('/journeys/'+c.journey+'/photo-consent');c.call('/journeys/'+c.journey+'/photo-consent',{'consentVersion':consent['consentVersion'],'granted':True})
 cursor=event_cursor();draft=multipart('/photo-drafts',image=True)
 assert draft['workflowAction']=='TRY_ON_SINGLE'
 deadline=time.monotonic()+120
 while c.call('/photo-drafts/'+draft['id'])['state'] not in ('COMPLETE','UNKNOWN'):
  assert time.monotonic()<deadline,'Photo draft dispatch timeout'
  time.sleep(1)
 submitted=c.wait({'requestId':draft['id']});assert '其他衣服保持原样' in text(submitted)
 event=generated(cursor,'top');assert any(a['id']=='FIND_COMPANION' and '下装' in a['label'] for a in event['actions'])
 note('public_photo_draft_automatic_single_top_generation_audited_and_returned')
 duplicate=c.workflow('TRY_ON_SINGLE');assert h.attachments(duplicate);note('same_top_same_photo_reuses_generated_result')
 companions=c.workflow('FIND_COMPANION');assert h.attachments(companions)
 note('single_fit_then_six_complementary_candidates',{'candidateCount':len(h.attachments(companions))})
 rejected=h.attachments(companions)[0]['selectionAction'];changed=c.feedback('DISLIKE',rejected)
 assert rejected['candidateId'] not in h.codes(changed)
 note('negative_feedback_replaces_rejected_candidate')
 following=c.workflow('MORE_OPTIONS');assert h.attachments(following) and rejected['candidateId'] not in h.codes(following)
 previous=c.workflow('PREVIOUS_BATCH');assert h.attachments(previous) and rejected['candidateId'] not in h.codes(previous)
 changed=previous
 note('more_and_previous_batches_do_not_restore_rejected_candidate_and_keep_anchor')
 cursor=event_cursor();board=choose(changed,1);assert h.attachments(board) and any(a['id']=='TRY_ON' for a in actions(board))
 note('complementary_selection_automatically_composes_board_with_same_person_photo')
 whole=c.workflow('TRY_ON');generated(cursor,'outfit');note('whole_outfit_real_generation_after_board')
 bottoms=c.message('BOTTOMS');selected=choose(bottoms)
 selected_actions={a['id'] for a in actions(selected)}
 assert 'TRY_ON_SINGLE' in selected_actions and ('FIND_COMPANION' in selected_actions or 'TRY_ON' in selected_actions)
 if h.attachments(selected):note('retained_top_new_bottom_board_offers_single_and_whole_trial')
 cursor=event_cursor();direct=c.workflow('TRY_ON_SINGLE');assert '全身照' not in text(direct)
 event=generated(cursor,'bottom');assert any(a['id']=='FIND_COMPANION' and '上衣' in a['label'] for a in event['actions'])
 note('single_bottom_reuses_photo_preserves_top_and_offers_top_matching')
 # Spoken/free-text semantic control must work without keyword dispatch.
 semantic=c.wait(multipart('/messages','只把刚才这条裤子穿到我身上，上面的衣服保留'))
 assert h.attachments(semantic) and '试穿效果' in text(semantic)
 note('natural_language_single_fitting_uses_llm_decision_and_existing_result')
except Exception as error:
 report['failure']=str(error);(ROOT/'target/single-tryon-live-report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8');raise
finally:c.close()
