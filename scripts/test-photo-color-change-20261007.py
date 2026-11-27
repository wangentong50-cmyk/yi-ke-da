"""Isolated live color changes against a public photo; never edits customer state."""
import importlib.util, json, pathlib, sys, time, uuid
ROOT=pathlib.Path(__file__).resolve().parents[1]
sys.stdout.reconfigure(encoding='utf-8')
def module(name,file):
    spec=importlib.util.spec_from_file_location(name,ROOT/'scripts'/file)
    m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m);return m
h=module('color_http','test-storefront-feedback.py')
f=module('color_fixture','showcase-test-fixtures.py')
MEMBER='--member' in sys.argv
OUT=ROOT/('target/photo-color-change-member-live.json' if MEMBER else 'target/photo-color-change-live.json')
report={'runtime':json.loads((ROOT/'target/runtime/preview-8092.metadata.json').read_text(encoding='utf-8-sig'))['JarSha256'],'checks':{}}
def save():OUT.write_text(json.dumps(report,ensure_ascii=False,indent=2,default=str),encoding='utf-8')
def note(name,**facts):
    report['checks'][name]={'pass':True,**facts};save();print(name+'=PASS',flush=True)
def text(c,prompt):
    boundary='Color'+uuid.uuid4().hex
    data=(f'--{boundary}\r\nContent-Disposition: form-data; name="text"\r\n\r\n{prompt}\r\n--{boundary}--\r\n').encode()
    return c.wait(c.call('/messages',data,content_type='multipart/form-data; boundary='+boundary))
def state(c):
    with f.database_module.database() as db,db.cursor() as cur:
        cur.execute('SELECT state_json FROM fashion_visual_guide_state WHERE journey_id=%s',(c.journey,))
        return json.loads(cur.fetchone()['state_json'])
def journal(c):
    with f.database_module.database() as db,db.cursor() as cur:
        cur.execute("SELECT request_id FROM fashion_recommendation_decisions WHERE journey_id=%s AND decision_kind='OPERATION_START' ORDER BY created_at DESC LIMIT 1",(c.journey,))
        request=cur.fetchone()['request_id']
        cur.execute('SELECT decision_kind,snapshot_json FROM fashion_recommendation_decisions WHERE journey_id=%s AND request_id=%s ORDER BY created_at',(c.journey,request))
        return request,{r['decision_kind']:json.loads(r['snapshot_json']) for r in cur.fetchall()}
def verify(c,reply,name,color,photo,anchor,excluded=()):
    codes=h.codes(reply);q=state(c)['query'];request,j=journal(c)
    assert q['category']=='BOTTOM' and q['color']==color and q['occasion']=='DAILY',q
    assert color not in q.get('excluded',{}).get('COLOR',[]),q
    assert c.call('/person-photo')['photoId']==photo,'Person template changed'
    v=j['VECTOR_RETRIEVAL'];assert v['semanticAvailable'] and v['effectiveHits']>0,v
    context=j['RECOMMENDATION_CONTEXT'];assert context['source']=='TEMPORARY_IMAGE' and context['targetSlot']=='BOTTOM',context
    assert context['query']['color']==color and context['anchorPresent'],context
    assert j['ORCHESTRATION']['references']==anchor,j['ORCHESTRATION']
    assert set(codes).isdisjoint(excluded),codes
    with f.database_module.database() as db,db.cursor() as cur:
        products=[]
        if codes:
            cur.execute("SELECT CONCAT('DATASET-',l.reference_code,'-',g.item_index) code,g.color_primary,g.category_code,g.sub_category_code FROM fashion_reference_garments g JOIN fashion_reference_looks l ON l.id=g.reference_look_id WHERE CONCAT('DATASET-',l.reference_code,'-',g.item_index) IN ("+','.join(['%s']*len(codes))+')',codes)
            products=cur.fetchall()
            assert len(products)==len(codes) and all(p['color_primary']==color and p['category_code']=='BOTTOM' for p in products),products
            if MEMBER and name in ['change_to_gray','change_to_black']:
                assert any(p['sub_category_code'] in ['CASUAL_PANTS','JEANS'] for p in products),'No product actually exercising memory override'
    kb=j.get('KNOWLEDGE_RETRIEVAL',{})
    if codes:assert kb.get('status') in ['RETRIEVED','CACHE_HIT'] and kb['evidence'],kb
    else:
        assert h.actions(reply),'Strict shortage must offer an explicit next step'
    note(name,request=request,count=len(codes),query=q,products=products,vector=v,context=context,knowledge=kb,reply=reply)
    return codes
try:
    with f.test_device() as token:
        c=h.Client(token)
        try:
            c.start(member=MEMBER);report['journey']=c.journey;report['principal']='MEMBER' if MEMBER else 'GUEST';save()
            consent=c.call('/journeys/'+c.journey+'/photo-consent')
            c.call('/journeys/'+c.journey+'/photo-consent',{'consentVersion':consent['consentVersion'],'granted':True})
            photo_path=pathlib.Path(r'D:\小红书\wet\纯净数据_20260801\原始套装图\003_Nanase_灰色针织阔腿裤.webp')
            boundary='ColorPhoto'+uuid.uuid4().hex
            data=(f'--{boundary}\r\nContent-Disposition: form-data; name="images"; filename="public-gray.webp"\r\nContent-Type: image/webp\r\n\r\n').encode()+photo_path.read_bytes()+f'\r\n--{boundary}--\r\n'.encode()
            draft=c.call('/photo-drafts',data,content_type='multipart/form-data; boundary='+boundary)
            until=time.monotonic()+240
            while time.monotonic()<until:
                status=c.call('/photo-drafts/'+draft['id'])
                if status['state']=='COMPLETE':break
                assert status['state'] not in ['UNKNOWN','ABANDONED'],status
                time.sleep(.5)
            else:raise AssertionError('Photo timeout')
            guide=c.wait({'requestId':draft['id']});directions=h.actions(guide)
            assert [a['label'] for a in directions]==['推荐上装（保留下装）','推荐下装（保留上装）'],directions
            photo=c.call('/person-photo')['photoId'];note('photo_two_directions_and_person',photoId=photo)
            initial=text(c,'保留照片里的上衣，推荐日常穿的裤子，这次不要黑色和灰色')
            assert h.codes(initial),initial
            _,j=journal(c);anchor=j['ORCHESTRATION']['references']
            note('initial_bottom_batch',count=len(h.codes(initial)),anchor=anchor,query=state(c)['query'])
            if MEMBER:
                with f.database_module.database() as db,db.cursor() as cur:
                    cur.execute('SELECT u.id FROM app_users u JOIN storefront_journeys j ON u.external_user_id=j.scoped_user_id WHERE j.id=%s',(c.journey,))
                    user=cur.fetchone()['id']
                    for category in ['CASUAL_PANTS','JEANS']:
                        for dimension,value in [('COLOR','GRAY'),('COLOR','BLACK'),('COLOR_TONE','DARK')]:
                            cur.execute("INSERT INTO fashion_user_preferences(app_user_id,dimension_code,value_code,polarity,weight,confidence,source,last_evidence,scope_type,scope_code) VALUES(%s,%s,%s,'NEGATIVE',1,1,'MEMBER_CONFIRMED','isolated color-priority fixture','CATEGORY',%s)",(user,dimension,value,category))
                    db.commit()
                before_preferences=c.call('/preferences')['preferences']
                assert len(before_preferences)==6,before_preferences
                note('member_negative_memory_fixture',preferences=before_preferences)
            gray=text(c,'保留上衣，裤子改成灰色，其他要求不变')
            gray_codes=verify(c,gray,'change_to_gray','GRAY',photo,anchor)
            assert gray_codes,'Expected existing gray inventory to be returned'
            black=text(c,'上衣不动，现在给我换成黑色的裤子，其他要求不变')
            black_codes=verify(c,black,'change_to_black','BLACK',photo,anchor)
            assert black_codes,'Expected existing black inventory to be returned'
            fresh=c.workflow('MORE_OPTIONS')
            verify(c,fresh,'refresh_preserves_black_and_anchor','BLACK',photo,anchor,black_codes)
            if MEMBER:
                assert c.call('/preferences')['preferences']==before_preferences,'Current request mutated long-term memory'
                note('explicit_request_does_not_rewrite_member_memory')
            report['status']='PASS';save()
        finally:c.close()
except BaseException as error:
    report['status']='FAILED';report['failure']=str(error)[:3500];save();raise
