"""Replay an audited photo in isolated HTTP journeys; never change its original customer session."""
import base64,email.utils,hashlib,hmac,importlib.util,json,pathlib,sys,time,urllib.parse,uuid
import requests
ROOT=pathlib.Path(__file__).resolve().parents[1]
sys.stdout.reconfigure(encoding='utf-8')
def module(name,file):
    spec=importlib.util.spec_from_file_location(name,ROOT/'scripts'/file)
    result=importlib.util.module_from_spec(spec);spec.loader.exec_module(result);return result
h=module('recognition_http','test-storefront-feedback.py')
f=module('recognition_fixture','showcase-test-fixtures.py')
audit=json.loads((ROOT/'target/latest-recognition-audit-20261007.json').read_text(encoding='utf-8'))
analysis=json.loads(audit['visual']['snapshot_json'])['analyses'][0]['result']
source=next(a for a in audit['assets'] if a['asset_id']==analysis['assetId'] and a['version']==analysis['version'])
cfg=f.database_module.configuration();bucket=cfg['oss.image.bucket-name']
endpoint=cfg['oss.image.endpoint'];endpoint=endpoint if '://' in endpoint else 'https://'+endpoint
parts=urllib.parse.urlparse(endpoint);key=source['object_key'].replace('\\','/')
date=email.utils.formatdate(usegmt=True)
signature=base64.b64encode(hmac.new(cfg['oss.image.access-key-secret'].encode(),('GET\n\n\n'+date+'\n/'+bucket+'/'+key).encode(),hashlib.sha1).digest()).decode()
response=requests.get(parts.scheme+'://'+bucket+'.'+parts.netloc+'/'+urllib.parse.quote(key,safe='/'),headers={
    'Date':date,'Authorization':'OSS '+cfg['oss.image.access-key-id']+':'+signature},timeout=30)
response.raise_for_status();photo=response.content
assert hashlib.sha256(photo).hexdigest()==analysis['contentHash']
report={'runtime':json.loads((ROOT/'target/runtime/preview-8092.metadata.json').read_text(encoding='utf-8-sig'))['JarSha256'],
        'checks':{},'customerSessionModified':False,'journeys':[]}
out=ROOT/'target/recognition-binding-http.json'
def note(name,**facts):
    report['checks'][name]={'pass':True,**facts};out.write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8');print(name+'=PASS',flush=True)
def upload(c):
    consent=c.call('/journeys/'+c.journey+'/photo-consent')
    c.call('/journeys/'+c.journey+'/photo-consent',{'consentVersion':consent['consentVersion'],'granted':True})
    boundary='Recognition'+uuid.uuid4().hex
    data=(f'--{boundary}\r\nContent-Disposition: form-data; name="images"; filename="recognition-replay.jpg"\r\nContent-Type: image/jpeg\r\n\r\n').encode()+photo+f'\r\n--{boundary}--\r\n'.encode()
    draft=c.call('/photo-drafts',data,content_type='multipart/form-data; boundary='+boundary)
    until=time.monotonic()+180
    while time.monotonic()<until:
        state=c.call('/photo-drafts/'+draft['id'])
        if state['state']=='COMPLETE':return c.wait({'requestId':draft['id']})
        assert state['state'] not in {'UNKNOWN','ABANDONED'},state
        time.sleep(.5)
    raise AssertionError('Photo dispatch timeout')
try:
    with f.test_device() as token:
        c=h.Client(token)
        try:
            c.start();report['journeys'].append(c.journey)
            reply=upload(c);choices=h.actions(reply)
            assert [a['label'] for a in choices]==['推荐上装（保留下装）','推荐下装（保留上装）'],choices
            note('real_photo_returns_two_directions',actions=choices)
            person=c.call('/person-photo');assert person['available'],person
            note('same_photo_is_ready_person_template',photoId=person['photoId'])
            reused=c.wait(c.call('/messages/from-current-photo',{'photoId':person['photoId']}))
            choices=h.actions(reused)
            assert [a['label'] for a in choices]==['推荐上装（保留下装）','推荐下装（保留上装）'],choices
            assert c.call('/person-photo')['photoId']==person['photoId']
            note('existing_photo_can_be_reused_without_upload',actions=choices)
            candidates=c.workflow(choices[0]['id']);codes=h.codes(candidates)
            assert 0<len(codes)<=6,candidates
            with f.database_module.database() as db,db.cursor() as cur:
                cur.execute("SELECT snapshot_json FROM fashion_recommendation_decisions WHERE journey_id=%s AND decision_kind='RECOMMENDATION_CONTEXT' ORDER BY created_at DESC LIMIT 1",(c.journey,));context=json.loads(cur.fetchone()['snapshot_json'])
                cur.execute("SELECT decision_kind,snapshot_json FROM fashion_recommendation_decisions WHERE journey_id=%s AND decision_kind IN ('VECTOR_RETRIEVAL','KNOWLEDGE_RETRIEVAL') ORDER BY created_at DESC LIMIT 2",(c.journey,));rag={r['decision_kind']:json.loads(r['snapshot_json']) for r in cur.fetchall()}
            assert context['source']=='TEMPORARY_IMAGE' and context['targetSlot']=='TOP',context
            assert rag['VECTOR_RETRIEVAL']['effectiveHits']>0,rag
            assert rag['KNOWLEDGE_RETRIEVAL']['status'] in {'RETRIEVED','CACHE_HIT'},rag
            note('direction_searches_real_inventory_with_both_rag',count=len(codes),codes=codes,vectorHits=rag['VECTOR_RETRIEVAL']['effectiveHits'],knowledgeStatus=rag['KNOWLEDGE_RETRIEVAL']['status'])
            assert c.call('/person-photo')['photoId']==person['photoId']
            note('recommendation_preserves_person_photo')
        finally:c.close()
    report['status']='PASS'
except BaseException as error:
    report['status']='FAILED';report['error']=str(error);raise
finally:out.write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8')
