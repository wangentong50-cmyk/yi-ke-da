"""Real shared RAG proof on isolated test journeys; public photo only."""
import importlib.util,json,pathlib,sys,time,io,hashlib,uuid
from PIL import Image
ROOT=pathlib.Path(__file__).resolve().parents[1]
sys.stdout.reconfigure(encoding='utf-8')
def module(name,file):
 s=importlib.util.spec_from_file_location(name,ROOT/'scripts'/file);m=importlib.util.module_from_spec(s);s.loader.exec_module(m);return m
h=module('usclient','test-storefront-feedback.py');p=module('usphoto','test-storefront-photo-guide.py');f=module('usfixtures','showcase-test-fixtures.py')
report={'checks':{},'journeys':[]}
path=ROOT/'target/unified-styling-live.json'
tryon_only='--resume-tryon' in sys.argv
if '--resume-top' in sys.argv or tryon_only:report=json.loads(path.read_text(encoding='utf-8'));report.pop('failure',None);report.pop('status',None)
for check in report['checks'].values():check.setdefault('runtimeJarHash',report.get('runtimeJarHash',''))
report['runtimeJarHash']=json.loads((ROOT/'target/runtime/preview-8092.metadata.json').read_text(encoding='utf-8-sig'))['JarSha256']
def save():path.write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8')
def note(name,**facts):report['checks'][name]={'pass':True,'runtimeJarHash':report['runtimeJarHash'],**facts};save();print(name+'=PASS',flush=True)
def photo_form():
 if '--photo-fixture' not in sys.argv:return p.photo_form('MY_CLOTHES')
 fixture=pathlib.Path(sys.argv[sys.argv.index('--photo-fixture')+1]);pixels=fixture.read_bytes()
 media={'.webp':'image/webp','.png':'image/png','.jpg':'image/jpeg','.jpeg':'image/jpeg'}.get(fixture.suffix.lower());assert media,fixture.suffix
 report['tryonFixture']={'path':str(fixture),'sha256':hashlib.sha256(pixels).hexdigest(),'reason':'Original oblique sample received inconsistent framing assessments; use a frontal dataset photo without changing the gate.'};save()
 boundary='UnifiedPhoto'+uuid.uuid4().hex
 body=(f'--{boundary}\r\nContent-Disposition: form-data; name="scenarioId"\r\n\r\nMY_CLOTHES\r\n--{boundary}\r\nContent-Disposition: form-data; name="images"; filename="person{fixture.suffix}"\r\nContent-Type: {media}\r\n\r\n').encode()+pixels+f'\r\n--{boundary}--\r\n'.encode()
 return body,'multipart/form-data; boundary='+boundary
def evidence(client,source,target):
 with f.database_module.database() as db,db.cursor() as cur:
  cur.execute("SELECT request_id,snapshot_json FROM fashion_recommendation_decisions WHERE journey_id=%s AND decision_kind='KNOWLEDGE_RETRIEVAL' ORDER BY created_at DESC LIMIT 1",(client.journey,));row=cur.fetchone();assert row,'Missing knowledge invocation'
  kb=json.loads(row['snapshot_json']);assert kb['source']==source and kb['evidence'] and kb['status'] in {'RETRIEVED','CACHE_HIT'},kb
  cur.execute("SELECT snapshot_json FROM fashion_recommendation_decisions WHERE journey_id=%s AND request_id=%s AND decision_kind='EXPERT_COLLABORATION'",(client.journey,row['request_id']));entries=cur.fetchall();assert len(entries)==1,entries
  expert=json.loads(entries[0]['snapshot_json']);r=expert['result'];assert expert['origin']=='STOREFRONT' and r['modelCalls']>=2,(expert,kb)
  # Review may legitimately reject stylist ordering. Test the supported fallback
  # explicitly; an outage or unvalidated model response is not an expert success.
  assert r['status'] in {'PASS','REVISION_LIMIT','NO_PROGRESS'},(expert,kb)
  assert {'STYLIST','CRITIC'}<=set(r['roles']),r
  codes=h.codes(latest[0]);assert len(codes)==6 and len(set(codes))==6,codes
  if r['status']!='PASS':
   assert r['issues'] and r['revisions']>=1,r
   assert codes==r['candidateIds'][:6],'Rejected proposal changed backend fallback order'
  cur.execute("SELECT g.category_code FROM fashion_reference_garments g JOIN fashion_reference_looks l ON l.id=g.reference_look_id WHERE CONCAT('DATASET-',l.reference_code,'-',g.item_index) IN ("+','.join(['%s']*len(codes))+")",codes)
  facts=cur.fetchall();assert len(facts)==6 and all(x['category_code']==target for x in facts),facts
  return {'requestId':row['request_id'],'rules':[{'id':e['ruleId'],'title':e['title'],'score':e['score']} for e in kb['evidence']],'modelCalls':r['modelCalls'],'expertStatus':r['status'],'expertApproved':r['status']=='PASS','fallbackVerified':r['status']!='PASS','issues':r['issues'],'source':source,'codes':codes}
latest=[None]
with f.test_device() as token:
 c=h.Client(token)
 try:
  c.start();report['journeys'].append(c.journey)
  for round_index,direction in enumerate(['TOP'] if '--resume-top' in sys.argv or tryon_only else ['BOTTOM','TOP']):
   if round_index:c.close();c.start();report['journeys'].append(c.journey)
   consent=c.call('/journeys/'+c.journey+'/photo-consent');c.call('/journeys/'+c.journey+'/photo-consent',{'consentVersion':consent['consentVersion'],'granted':True})
   body,ctype=photo_form();draft=c.call('/photo-drafts',body,content_type=ctype)
   until=time.monotonic()+180
   while time.monotonic()<until:
    state=c.call('/photo-drafts/'+draft['id'])
    if state['state']=='COMPLETE':break
    assert state['state'] not in {'ABANDONED','UNKNOWN'},state
    time.sleep(.5)
   else:raise AssertionError('Upload not dispatched')
   guide=c.wait({'requestId':draft['id']});photo=c.call('/person-photo')
   if tryon_only:assert photo['readyForTryOn'],('Person assessment did not approve this fixture',photo)
   label='推荐下装' if direction=='BOTTOM' else '推荐上装'
   choice=next(a for a in h.actions(guide) if a['id'].startswith('OWN_MATCH|') and label in a['label'])
   latest[0]=c.workflow(choice['id']);proof=evidence(c,'TEMPORARY_IMAGE',direction);note('tryon_setup_recommendation' if tryon_only else 'own_photo_to_'+direction.lower(),**proof)
   if not tryon_only:
    old=set(h.codes(latest[0]));latest[0]=c.workflow('MORE_OPTIONS');proof=evidence(c,'TEMPORARY_IMAGE',direction)
    assert old.isdisjoint(h.codes(latest[0]));assert c.call('/person-photo')==photo
    note('own_refresh_'+direction.lower(),**proof)
   boards=[]
   for i in [0] if tryon_only else [0,1]:
    if i:latest[0]=c.workflow('BACK_TO_CANDIDATES')
    board=c.wait(c.call('/actions/select',{'action':h.attachments(latest[0])[i]['selectionAction']}));image=h.attachments(board)[0]
    data=c.call(image['dataUrl'].removeprefix('/api/storefront'),raw=True);Image.open(io.BytesIO(data)).verify();boards.append(data)
    (ROOT/'target'/('unified-tryon-board.png' if tryon_only else 'unified-own-'+direction.lower()+'-'+str(i)+'.png')).write_bytes(data)
    history=c.call('/outfit-history');assert history and history[0]['imageUrl']==image['dataUrl'];assert c.call('/person-photo')==photo
   if not tryon_only:
    assert hashlib.sha256(boards[0]).digest()!=hashlib.sha256(boards[1]).digest()
    first,second=[Image.open(io.BytesIO(b)).convert('RGB') for b in boards];assert first.size==second.size==(900,1200)
    region=(0,100,900,610) if direction=='BOTTOM' and '外套' not in choice['label'] else (0,635,900,1200)
    assert first.crop(region).tobytes()==second.crop(region).tobytes(),'Retained garment changed'
    note('own_auto_boards_reuse_anchor_'+direction.lower(),historyCount=len(history))
   if direction=='TOP' and '--tryon' in sys.argv:
    cursor=max([e['id'] for e in c.call('/events')]+[0])
    c.workflow('TRY_ON');assert c.call('/person-photo')==photo
    until=time.monotonic()+600;event=None
    while time.monotonic()<until:
     events=c.call('/events?after='+str(cursor));event=next((e for e in events if e['kind']=='IMAGE'),None)
     if event:break
     failed=next((e for e in events if e['kind']=='TEXT'),None)
     assert not failed,('Try-on completion reported failure',failed)
     time.sleep(2)
    assert event and event.get('imageUrl'),'Try-on did not publish an image'
    data=c.call(event['imageUrl'].removeprefix('/api/storefront'),raw=True);assert len(data)>10000;Image.open(io.BytesIO(data)).verify()
    (ROOT/'target/unified-own-tryon.png').write_bytes(data)
    # Delivery can precede the producer's final bookkeeping. Wait for durable
    # receipt/step completion before logout, so image bytes alone cannot pass.
    deadline=time.monotonic()+60;states=None
    while time.monotonic()<deadline:
     with f.database_module.database() as db,db.cursor() as cur:
      cur.execute("SELECT r.status AS receipt_status,p.status AS plan_status,s.status AS step_status FROM agent_plan_receipts r JOIN agent_plans p ON p.plan_id=r.plan_id AND p.revision=r.revision JOIN agent_plan_steps s ON s.plan_id=r.plan_id AND s.revision=r.revision AND s.step_id='receipt' WHERE r.task_id=%s",(event.get('taskId'),));states=cur.fetchone()
     if states and states['receipt_status']=='SUCCEEDED' and states['step_status']=='SUCCEEDED' and states['plan_status']=='COMPLETED':break
     time.sleep(.5)
    else:raise AssertionError(('Image delivered but durable plan incomplete',states))
    note('own_confirmed_outfit_tryon_delivered',imageBytes=len(data),taskId=event.get('taskId'),samePhotoId=photo['photoId'],durableStates=states)

  report['status']='PASS';save()
 except Exception as error:
  report['status']='FAILED';report['failure']=str(error)[:3500];save();raise
 finally:c.close()
