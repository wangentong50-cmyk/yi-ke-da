"""Isolated real HTTP acceptance for scene continuity, applicable MD and shared photo context."""
import importlib.util, io, json, pathlib, sys, time, uuid
from PIL import Image

ROOT=pathlib.Path(__file__).resolve().parents[1]
sys.stdout.reconfigure(encoding='utf-8')
def module(name,file):
    spec=importlib.util.spec_from_file_location(name,ROOT/'scripts'/file)
    obj=importlib.util.module_from_spec(spec);spec.loader.exec_module(obj);return obj
h=module('context_http','test-storefront-feedback.py')
f=module('context_fixture','showcase-test-fixtures.py')
OUT=ROOT/'target/rag-context-live.json'
report={'checks':{},'journeys':[],'runtime':json.loads((ROOT/'target/runtime/preview-8092.metadata.json').read_text(encoding='utf-8-sig'))['JarSha256']}
def save():OUT.write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8')
def note(name,**facts):
    report['checks'][name]={'pass':True,**facts};save();print(name+'=PASS',flush=True)
def text(c,value):
    boundary='Context'+uuid.uuid4().hex
    data=(f'--{boundary}\r\nContent-Disposition: form-data; name="text"\r\n\r\n{value}\r\n--{boundary}--\r\n').encode()
    return c.wait(c.call('/messages',data,content_type='multipart/form-data; boundary='+boundary))
def state(c):
    with f.database_module.database() as db,db.cursor() as cur:
        cur.execute('SELECT state_json FROM fashion_visual_guide_state WHERE journey_id=%s',(c.journey,))
        return json.loads(cur.fetchone()['state_json'])
def evidence(c,reply,target,name,source='EXTERNAL_CANDIDATE',anchor=None,excluded=()):
    codes=h.codes(reply);assert 1<=len(codes)<=6 and len(set(codes))==len(codes),reply
    assert not set(codes).intersection(excluded),codes
    with f.database_module.database() as db,db.cursor() as cur:
        cur.execute("SELECT request_id,snapshot_json FROM fashion_recommendation_decisions WHERE journey_id=%s AND decision_kind='RECOMMENDATION_CONTEXT' ORDER BY created_at DESC LIMIT 1",(c.journey,))
        row=cur.fetchone();assert row,'Shared recommendation context missing'
        request=row['request_id'];context=json.loads(row['snapshot_json'])
        assert context['source']==source and context['targetSlot']==target and context['occasion']=='COMMUTE',context
        assert context['query']['occasion']=='COMMUTE' and context['weather']['city']=='武汉',context
        assert isinstance(context['weather']['temperature'],int),context
        cur.execute('SELECT decision_kind,snapshot_json FROM fashion_recommendation_decisions WHERE journey_id=%s AND request_id=%s',(c.journey,request))
        facts={r['decision_kind']:json.loads(r['snapshot_json']) for r in cur.fetchall()}
        vector=facts['VECTOR_RETRIEVAL'];assert vector['semanticAvailable'] and vector['effectiveHits']>0,vector
        assert vector['diagnostics']['provenanceRejected']==0,vector
        kb=facts['KNOWLEDGE_RETRIEVAL'];assert kb['status'] in {'RETRIEVED','CACHE_HIT'} and kb['evidence'],kb
        assert kb['applicabilityPolicy']=='structured-applicability-v2',kb
        ids={e['ruleId'] for e in kb['evidence']}
        if not context['anchorPresent']:assert ids.isdisjoint({'R003','R004','R005','R006','R007','R008','R009','R010','R011','R012','R014','R018','R020'}),kb
        assert 'R016' not in ids,'Daily-only rule used for commute'
        assert not ids.intersection(r['ruleId'] for r in kb['rejected']),kb
        result=facts['EXPERT_COLLABORATION']['result'];assert result['modelCalls']>=2,result
        assert result['status'] in {'PASS','REVISION_LIMIT','NO_PROGRESS'},result
        cur.execute("SELECT CONCAT('DATASET-',l.reference_code,'-',g.item_index) code,g.category_code,g.sub_category_code,g.color_primary FROM fashion_reference_garments g JOIN fashion_reference_looks l ON l.id=g.reference_look_id WHERE l.reference_status='ACTIVE' AND CONCAT('DATASET-',l.reference_code,'-',g.item_index) IN ("+','.join(['%s']*len(codes))+')',codes)
        items=cur.fetchall();assert len(items)==len(codes) and all(i['category_code']==target for i in items),items
        light={'WHITE','OFF_WHITE','CREAM','IVORY','LIGHT_GRAY','LIGHT_GREY','LIGHT_BLUE','LIGHT_PINK'}
        assert all(i['sub_category_code'] not in {'POLO','POLO_SHIRT'} or i['color_primary'] not in light for i in items),items
    s=state(c)
    if anchor:assert s['anchorCode']==anchor and s['query']['occasion']=='COMMUTE',s
    projection=c.call('/journey-insights')['decisions']
    assert any(d['kind']=='RECOMMENDATION_CONTEXT' and d['facts'].get('occasion')=='COMMUTE' for d in projection),projection
    note(name,requestId=request,count=len(codes),codes=codes,context=context,
         vector=vector,knowledge=kb,expertStatus=result['status'],modelCalls=result['modelCalls'])
    return codes
def select(c,reply,index=0):return c.wait(c.call('/actions/select',{'action':h.attachments(reply)[index]['selectionAction']}))
def new_journey(c):c.set_session(c.call('/journeys',{}));report['journeys'].append(c.journey)
def upload(c):
    consent=c.call('/journeys/'+c.journey+'/photo-consent')
    c.call('/journeys/'+c.journey+'/photo-consent',{'consentVersion':consent['consentVersion'],'granted':True})
    image=pathlib.Path(r'D:\小红书\wet\纯净数据_20260801\原始套装图\003_Nanase_灰色针织阔腿裤.webp')
    boundary='ContextPhoto'+uuid.uuid4().hex
    data=(f'--{boundary}\r\nContent-Disposition: form-data; name="images"; filename="public-gray.webp"\r\nContent-Type: image/webp\r\n\r\n').encode()+image.read_bytes()+f'\r\n--{boundary}--\r\n'.encode()
    draft=c.call('/photo-drafts',data,content_type='multipart/form-data; boundary='+boundary)
    until=time.monotonic()+180
    while time.monotonic()<until:
        current=c.call('/photo-drafts/'+draft['id'])
        if current['state']=='COMPLETE':break
        assert current['state'] not in {'UNKNOWN','ABANDONED'},current
        time.sleep(.5)
    else:raise AssertionError('Photo dispatch timeout')
    return c.wait({'requestId':draft['id']})
try:
    with f.test_device() as token:
        c=h.Client(token)
        try:
            c.start(member=True);report['journeys'].append(c.journey)
            text(c,'我不喜欢浅色的POLO衫，请记住这个偏好，推荐其他颜色的POLO')
            prefs=c.call('/preferences')['preferences']
            assert any(p['scopeCode']=='POLO' and p['dimensionCode']=='COLOR_TONE' and p['valueCode']=='LIGHT' for p in prefs),prefs
            note('isolated_member_negative_saved',preferenceCount=len(prefs))
            initial=text(c,'请推荐适合通勤的上衣，颜色不限，款式尽量多样')
            top=evidence(c,initial,'TOP','direct_commute_top')[0];select(c,initial)
            pants=c.workflow('FIND_COMPANION')
            old=evidence(c,pants,'BOTTOM','catalog_keep_top_commute_bottom',anchor=top)
            fresh=c.workflow('MORE_OPTIONS')
            evidence(c,fresh,'BOTTOM','catalog_refresh_same_scene_anchor',anchor=top,excluded=old)
            board=select(c,fresh);images=h.attachments(board);assert images,board
            data=c.call(images[0]['dataUrl'].removeprefix('/api/storefront'),raw=True);Image.open(io.BytesIO(data)).verify()
            (ROOT/'target/rag-context-catalog-board.png').write_bytes(data)
            note('catalog_selection_board',imageBytes=len(data))
            new_journey(c)
            initial=text(c,'给我推荐适合通勤的下装，颜色和版型不限')
            bottom=evidence(c,initial,'BOTTOM','direct_commute_bottom')[0];select(c,initial)
            tops=c.workflow('FIND_COMPANION');evidence(c,tops,'TOP','catalog_keep_bottom_commute_top',anchor=bottom)
            new_journey(c)
            text(c,'先找日常休闲的上衣，稍后我用自己的照片搭配')
            guide=upload(c);choices=h.actions(guide)
            assert [a['label'] for a in choices]==['推荐上装（保留下装）','推荐下装（保留上装）'],choices
            assert state(c)['query']['occasion']=='DAILY',state(c)
            photo=c.call('/person-photo');assert photo['available'],photo
            note('photo_two_directions_preserve_scene',photoId=photo['photoId'],occasion='DAILY')
            tops=text(c,'现在改成通勤，保留照片里的裤子，帮我推荐搭配的上衣，颜色按我的喜好来')
            assert state(c)['query']['occasion']=='COMMUTE',state(c)
            old=evidence(c,tops,'TOP','photo_keep_bottom_commute_top',source='TEMPORARY_IMAGE')
            kb=report['checks']['photo_keep_bottom_commute_top']['knowledge']
            assert 'R009' not in {e['ruleId'] for e in kb['evidence']},kb
            fresh=c.workflow('MORE_OPTIONS')
            evidence(c,fresh,'TOP','photo_refresh_shared_context',source='TEMPORARY_IMAGE',excluded=old)
            assert c.call('/person-photo')['photoId']==photo['photoId']
            board=select(c,fresh);images=h.attachments(board);assert images,board
            data=c.call(images[0]['dataUrl'].removeprefix('/api/storefront'),raw=True);Image.open(io.BytesIO(data)).verify()
            (ROOT/'target/rag-context-photo-board.png').write_bytes(data)
            history=c.call('/outfit-history');assert history,history
            note('photo_selection_board_and_history',imageBytes=len(data),historyCount=len(history))
            report['status']='PASS';save()
        finally:c.close()
except BaseException as error:
    report['status']='FAILED';report['failure']=str(error)[:3500];save();raise
