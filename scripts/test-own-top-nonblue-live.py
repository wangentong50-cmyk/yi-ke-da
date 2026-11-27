"""Isolated public-photo acceptance: retain own top, retrieve non-blue bottoms. No customer replay."""
import importlib.util,json,pathlib,uuid
ROOT=pathlib.Path(__file__).resolve().parents[1]
s=importlib.util.spec_from_file_location('matrix',ROOT/'scripts/test-search-contract-live-matrix.py');m=importlib.util.module_from_spec(s);s.loader.exec_module(m)
out=ROOT/'target/color-or-photo-fix-20261026/web-own-top';out.mkdir(parents=True,exist_ok=True)
row={'name':'own-top-nonblue-bottom','steps':[],'publicPhotoFixture':True}
with m.fixtures.test_device() as token:
 c=m.h.Client(token)
 try:
  c.start();row['journey']=c.journey
  consent=c.call('/journeys/'+c.journey+'/photo-consent');c.call('/journeys/'+c.journey+'/photo-consent',{'consentVersion':consent['consentVersion'],'granted':True})
  rid,reply,_=m.send(c,image=ROOT/'target/kiosk-public-person.jpg');row['steps'].append({'requestId':rid,'text':m.text(reply)})
  retakes=0
  for _ in range(8):
   if m.h.attachments(reply):break
   choices=[a for a in m.actions(reply) if a['id'].startswith('OWN_MATCH|')]
   if choices:
    choice=next((a for a in choices if '推荐下' in a['label'] or '保留上装' in a['label'] and '黑' in a['label']),None)
    assert choice,'No identifiable black-top direction in public fixture choices'
    reply=c.workflow(choice['id']);continue
   views=c.call('/photo-recognition/current')
   pending=next((v for v in views if v['status']=='NEEDS_CONFIRMATION'),None)
   if pending:
    top=next(g for g in pending['result']['garments'] if g['category']=='TOP')
    fields=top.get('evidence',{}).get('confirmationFields',[])
    assert fields and set(fields)<={'COLOR','CATEGORY'},fields
    confirmed=c.call('/photo-recognition/confirm',{'id':pending['id'],'revision':pending['revision'],'requestId':str(uuid.uuid4()),'garmentId':top['anchorId'],'mode':'CONFIRM_FIELDS','color':'BLACK' if 'COLOR' in fields else None,'category':'TOP' if 'CATEGORY' in fields else None,'fit':None,'pattern':None,'polygon':[]})
    reply=c.wait(c.call('/photo-recognition/continue',{'id':confirmed['id'],'revision':str(confirmed['revision'])}));continue
   direction=next((v for v in views if v['status']=='NEEDS_DIRECTION'),None)
   if direction is None:
    direction=next((v for v in views if v['status']=='NEEDS_RETAKE'),None)
    if direction:
     retakes+=1;row['explicitPhotoRetakes']=retakes
     assert retakes<=1,'Public photo still unusable after one offered manual retry'
   assert direction,m.text(reply)
   reply=c.wait(c.call('/photo-recognition/retry',{'id':direction['id'],'revision':str(direction['revision']),'sourceCategory':'TOP'}))
  assert m.h.attachments(reply),m.text(reply)
  row['initialCount']=len(m.h.attachments(reply))
  rid,reply,_=m.send(c,'继续保留我照片里的黑色上衣，给我搭配除蓝色之外的裤子。')
  row['steps'].append({'requestId':rid,'text':m.text(reply),'imageCount':len(m.h.attachments(reply))})
  events=m.audit(c,rid);row['evidence']=[e for e in events if e['kind'] in ['PHOTO_ANCHOR_BOUND','RETRIEVAL_CONDITIONS','FILTER_REJECTIONS','RETRIEVAL_FUNNEL','COLOR_PLAN_REJECTED']]
  anchor=next(e['details'] for e in events if e['kind']=='PHOTO_ANCHOR_BOUND')
  assert anchor['target']['category'] in ['BOTTOM','PANTS','JEANS','CASUAL_PANTS'],anchor['target']
  conditions=[v for e in events if e['kind']=='RETRIEVAL_CONDITIONS' for v in e['details'].get('conditions',[])]
  assert any(v.get('operation')=='EXCLUDE' and v.get('value')=='BLUE' and v.get('strength')=='HARD' for v in conditions),'Non-blue requirement never reached actual retrieval'
  if not m.h.attachments(reply):
   rejected=next((e['details'].get('reasons',{}) for e in events if e['kind']=='FILTER_REJECTIONS'),{})
   funnel=next((e['details'] for e in events if e['kind']=='RETRIEVAL_FUNNEL'),{})
   complete_empty=funnel.get('returned')==0 and funnel.get('hardMatched')==0 and not funnel.get('scanLimited',True) and funnel.get('structuredScans') and all(s.get('completion')=='EXHAUSTED' for s in funnel['structuredScans'])
   assert rejected.get('COLOR_POLICY_OR_UNKNOWN_EVIDENCE',0)>0 or complete_empty,m.text(reply)
   assert any(a['id'].startswith('PHOTO_MATCH_CONTINUE|') for a in m.actions(reply)),'Photo-bound retry disappeared'
   row['classification']='INSUFFICIENT_VERIFIED_COLOR_DATA' if rejected.get('COLOR_POLICY_OR_UNKNOWN_EVIDENCE',0)>0 else 'NO_ELIGIBLE_UNSEEN_CANDIDATES'
  else:
   assert all(a.get('selectionAction',{}).get('type') in ['TEMPORARY_EXTERNAL_CANDIDATE','EXTERNAL_COMPANION'] for a in m.h.attachments(reply))
  row['passed']=True
 except Exception as exc:row.update(passed=False,error=type(exc).__name__+': '+str(exc)[:1800])
 finally:
  try:c.close()
  except Exception:pass
(out/'report.json').write_text(json.dumps(row,ensure_ascii=False,indent=2),encoding='utf-8')
print(json.dumps({k:row.get(k) for k in ['name','passed','classification','error']},ensure_ascii=False))
raise SystemExit(0 if row.get('passed') else 1)
