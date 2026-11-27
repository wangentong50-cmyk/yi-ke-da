"""Owned isolated HTTP acceptance for semantic target requirements; never touches customer data."""
import importlib.util, io, json, pathlib, sys, time, uuid
from PIL import Image

ROOT=pathlib.Path(__file__).resolve().parents[1]
sys.stdout.reconfigure(encoding='utf-8')
def module(name,file):
    spec=importlib.util.spec_from_file_location(name,ROOT/'scripts'/file)
    result=importlib.util.module_from_spec(spec);spec.loader.exec_module(result);return result
h=module('target_http','test-storefront-feedback.py')
f=module('target_fixture','showcase-test-fixtures.py')
OUT=ROOT/'target/target-conditions-live.json'
report={'checks':{},'journeys':[],'runtime':json.loads((ROOT/'target/runtime/preview-8092.metadata.json').read_text(encoding='utf-8-sig'))['JarSha256']}
if '--photo-only' in sys.argv and OUT.exists():
    previous_report=json.loads(OUT.read_text(encoding='utf-8'))
    assert previous_report['runtime']==report['runtime'],'Cannot combine evidence from different builds'
    report['checks']=previous_report['checks'];report['journeys']=previous_report['journeys']
    report['continuedFrom']='target-conditions-live-white-preparation-wait.json'
LIVELY={'RED','ORANGE','YELLOW','PINK','SKY_BLUE','LIGHT_BLUE','LIGHT_YELLOW','LIGHT_GREEN','MINT_GREEN','CORAL','LIGHT_PINK'}
def save():OUT.write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8')
def note(name,**facts):
    report['checks'][name]={'pass':True,**facts};save();print(name+'=PASS',flush=True)
def text(c,value):
    boundary='Target'+uuid.uuid4().hex
    data=(f'--{boundary}\r\nContent-Disposition: form-data; name="text"\r\n\r\n{value}\r\n--{boundary}--\r\n').encode()
    return c.wait(c.call('/messages',data,content_type='multipart/form-data; boundary='+boundary))
def state(c):
    with f.database_module.database() as db,db.cursor() as cur:
        cur.execute('SELECT state_json FROM fashion_visual_guide_state WHERE journey_id=%s',(c.journey,))
        return json.loads(cur.fetchone()['state_json'])
def facts(c):
    with f.database_module.database() as db,db.cursor() as cur:
        cur.execute("SELECT request_id FROM fashion_recommendation_decisions WHERE journey_id=%s AND decision_kind='OPERATION_START' ORDER BY created_at DESC LIMIT 1",(c.journey,))
        row=cur.fetchone();assert row,'Missing recommendation context'
        cur.execute('SELECT decision_kind,snapshot_json FROM fashion_recommendation_decisions WHERE journey_id=%s AND request_id=%s',(c.journey,row['request_id']))
        return {r['decision_kind']:json.loads(r['snapshot_json']) for r in cur.fetchall()}
def evidence(c,reply,name,source,palette=True,excluded=(),target='TOP'):
    codes=h.codes(reply);assert len(codes)<=6 and not set(codes).intersection(excluded),(codes,reply)
    current=state(c);journal=facts(c);context=journal.get('RECOMMENDATION_CONTEXT',{})
    if codes:assert context['source']==source and context['targetSlot']==target,context
    if palette:
        assert current['query']['palette']=='LIVELY',(current,context)
        if codes:assert context['query']['palette']=='LIVELY',context
        assert current['query'].get('intent'),current
    assert current['query']['occasion']=='DAILY',current
    if codes:assert context['occasion']=='DAILY' and context['weather']['city']=='武汉',context
    vector=journal['VECTOR_RETRIEVAL'];assert vector['semanticAvailable'] and vector['effectiveHits']>0,vector
    kb=journal.get('KNOWLEDGE_RETRIEVAL',{'status':'NOT_INVOKED_NO_ELIGIBLE_POOL'})
    if codes:assert kb['status'] in {'RETRIEVED','CACHE_HIT'} and kb['evidence'],kb
    if not codes:
        # A refresh is allowed to exhaust the strict inventory. Check the actual
        # catalogue before accepting a clarification instead of assuming six exist.
        assert excluded,reply
        with f.database_module.database() as db,db.cursor() as cur:
            cur.execute("SELECT CONCAT('DATASET-',l.reference_code,'-',g.item_index) code,g.color_primary,g.attributes_json FROM fashion_reference_garments g JOIN fashion_reference_looks l ON l.id=g.reference_look_id WHERE g.category_code='TOP'")
            eligible=[]
            for p in cur.fetchall():
                annotation=json.loads(p['attributes_json'] or '{}');color=annotation.get('colors',{}).get('estimatedHex','');confidence=annotation.get('confidence',{}).get('color',0)
                if p['color_primary'] not in LIVELY or confidence<.85 or len(color)!=7:continue
                rgb=[int(color[i:i+2],16)/255 for i in [1,3,5]]
                if max(rgb)>=.72 and (max(rgb)-min(rgb))/max(rgb)>=.16:eligible.append(p['code'])
            assert set(eligible)<=set(excluded),(eligible,excluded)
        reply_text=reply.get('reply',reply).get('text',reply.get('message',''))
        assert h.actions(reply) or any(word in reply_text for word in ['调整','放宽','松哪','松一','继续保留']),reply
        note(name,count=0,outcome='STRICT_INVENTORY_EXHAUSTED_ASK_BEFORE_RELAXATION',eligibleInventoryCount=len(eligible),query=current['query'],context=context,vector=vector,knowledge=kb)
        return []
    with f.database_module.database() as db,db.cursor() as cur:
        cur.execute("SELECT CONCAT('DATASET-',l.reference_code,'-',g.item_index) code,g.color_primary,g.category_code,g.sub_category_code,g.attributes_json FROM fashion_reference_garments g JOIN fashion_reference_looks l ON l.id=g.reference_look_id WHERE CONCAT('DATASET-',l.reference_code,'-',g.item_index) IN ("+','.join(['%s']*len(codes))+')',codes)
        products=cur.fetchall()
        assert len(products)==len(codes) and all(p['category_code']==target for p in products),products
        if palette:
            assert all(p['color_primary'] in LIVELY for p in products),products
            for p in products:
                annotation=json.loads(p.pop('attributes_json'));color=annotation['colors']['estimatedHex'];confidence=annotation['confidence']['color']
                rgb=[int(color[i:i+2],16)/255 for i in [1,3,5]]
                assert confidence>=.85 and max(rgb)>=.72 and (max(rgb)-min(rgb))/max(rgb)>=.16,(p,color,confidence)
                p['estimatedHex']=color;p['colorConfidence']=confidence
        else:
            for p in products:p.pop('attributes_json',None)
    note(name,count=len(codes),codes=codes,products=products,query=current['query'],context=context,vector=vector,knowledge=kb,
         expertStatus=journal.get('EXPERT_COLLABORATION',{}).get('result',{}).get('status'))
    return codes
def next_journey(c):c.set_session(c.call('/journeys',{}));report['journeys'].append(c.journey)
def select(c,reply,index=0):return c.wait(c.call('/actions/select',{'action':h.attachments(reply)[index]['selectionAction']}))
def upload(c):
    consent=c.call('/journeys/'+c.journey+'/photo-consent')
    c.call('/journeys/'+c.journey+'/photo-consent',{'consentVersion':consent['consentVersion'],'granted':True})
    path=pathlib.Path(r'D:\小红书\wet\纯净数据_20260801\原始套装图\003_Nanase_灰色针织阔腿裤.webp')
    boundary='TargetPhoto'+uuid.uuid4().hex
    data=(f'--{boundary}\r\nContent-Disposition: form-data; name="images"; filename="public-gray.webp"\r\nContent-Type: image/webp\r\n\r\n').encode()+path.read_bytes()+f'\r\n--{boundary}--\r\n'.encode()
    draft=c.call('/photo-drafts',data,content_type='multipart/form-data; boundary='+boundary)
    until=time.monotonic()+180
    while time.monotonic()<until:
        current=c.call('/photo-drafts/'+draft['id'])
        if current['state']=='COMPLETE':break
        assert current['state'] not in {'UNKNOWN','ABANDONED'},current
        time.sleep(.5)
    else:raise AssertionError('Photo dispatch timeout')
    return c.wait({'requestId':draft['id']})
def photo_facts(c):
    with f.database_module.database() as db,db.cursor() as cur:
        cur.execute('SELECT scoped_user_id FROM storefront_journeys WHERE id=%s',(c.journey,));user=cur.fetchone()['scoped_user_id']
        cur.execute('SELECT id FROM app_users WHERE external_user_id=%s',(user,))
        identity=cur.fetchone();assert identity,'Missing scope identity'
        cur.execute('SELECT snapshot_json FROM temporary_garment_selection_sessions WHERE app_user_id=%s',(identity['id'],));row=cur.fetchone()
        assert row,'Missing persisted visual references'
        return json.loads(row['snapshot_json'])
try:
    with f.test_device() as token:
        c=h.Client(token)
        try:
            c.start(member=True);report['journeys'].append(c.journey)
            if '--photo-only' not in sys.argv:
                initial=text(c,'推荐一批日常穿的上衣，要青春一点，颜色要鲜亮一点')
                old=evidence(c,initial,'direct_lively_tops','EXTERNAL_CANDIDATE')
                before=state(c)['query'];fresh=c.workflow('MORE_OPTIONS')
                evidence(c,fresh,'direct_refresh_preserves_palette','EXTERNAL_CANDIDATE',excluded=old)
                assert state(c)['query']==before
                next_journey(c)
                bottoms=text(c,'先给我推荐日常穿的裤子，颜色版型不限');selected=h.codes(bottoms)[0];select(c,bottoms)
                tops=text(c,'保留刚才这条裤子，给我推荐青春一点、颜色鲜亮一点的上衣')
                evidence(c,tops,'catalog_anchor_lively_tops','EXTERNAL_CANDIDATE')
                assert state(c)['anchorCode']==selected,state(c)
                next_journey(c)
                base_tops=text(c,'先推荐日常穿的上衣，颜色版型不限');top_anchor=h.codes(base_tops)[0];select(c,base_tops)
                reverse=text(c,'保留刚才这件上衣，帮我搭配黑色裤子，日常穿，版型不限')
                reverse_codes=evidence(c,reverse,'catalog_top_to_black_bottoms','EXTERNAL_CANDIDATE',palette=False,target='BOTTOM')
                assert state(c)['anchorCode']==top_anchor and state(c)['query']['color']=='BLACK'
                reverse_query=state(c)['query'];reverse_fresh=c.workflow('MORE_OPTIONS')
                evidence(c,reverse_fresh,'catalog_bottom_refresh_keeps_anchor_and_black','EXTERNAL_CANDIDATE',palette=False,excluded=reverse_codes,target='BOTTOM')
                assert state(c)['query']==reverse_query and state(c)['anchorCode']==top_anchor
                next_journey(c)
            guide=upload(c);choices=h.actions(guide)
            assert [a['label'] for a in choices]==['推荐上装（保留下装）','推荐下装（保留上装）'],choices
            note('photo_has_only_two_directions')
            visual=photo_facts(c);report['photoSnapshot']=visual;save()
            assert visual['references'] and all('fit' in r and 'fitConfidence' in r for r in visual['references']),visual
            assert visual['analyses'] and all(a['result']['schemaVersion']=='temporary-garments-v2' for a in visual['analyses']),visual
            note('photo_schema_v2_fit_persisted',fits=[{'category':r['category'],'fit':r['fit'],'confidence':r['fitConfidence']} for r in visual['references']])
            photo=c.call('/person-photo');assert photo['available'],photo
            tops=text(c,'保留照片里的裤子，找日常穿的上衣，要青春一点，颜色要鲜亮一点')
            old=evidence(c,tops,'photo_anchor_lively_tops','TEMPORARY_IMAGE')
            before=state(c)['query'];fresh=c.workflow('MORE_OPTIONS')
            evidence(c,fresh,'photo_refresh_preserves_palette','TEMPORARY_IMAGE',excluded=old)
            assert state(c)['query']==before and c.call('/person-photo')['photoId']==photo['photoId']
            board=select(c,fresh if h.attachments(fresh) else tops);images=h.attachments(board)
            continuation_attempts=0
            until=time.monotonic()+180
            while not images and time.monotonic()<until:
                assert any(a['id']=='MAKE_BOARD' for a in h.actions(board)),board
                time.sleep(5);board=c.workflow('MAKE_BOARD');images=h.attachments(board);continuation_attempts+=1
            assert images,board
            data=c.call(images[0]['dataUrl'].removeprefix('/api/storefront'),raw=True);Image.open(io.BytesIO(data)).verify()
            (ROOT/'target/target-conditions-photo-board.png').write_bytes(data)
            assert c.call('/outfit-history')
            note('photo_choice_board_keeps_target',bytes=len(data),photoId=photo['photoId'],whitePreparationContinuationAttempts=continuation_attempts,
                 completionMode='IMMEDIATE_AUTO_BOARD' if continuation_attempts==0 else 'EXISTING_MAKE_BOARD_CONTINUATION_AFTER_WHITE_PREPARATION')
            impossible=text(c,'保留刚才裤子，严格只找藏青色上衣，同时必须是鲜亮色系，不能放宽')
            assert not h.attachments(impossible),impossible
            assert state(c)['query']['palette']=='LIVELY',state(c)
            note('conflicting_constraints_do_not_silently_relax',reply=impossible)
            next_journey(c)
            feedback_batch=text(c,'推荐日常穿的鲜亮色系上衣，版型不限')
            rejected=c.feedback('DISLIKE',h.attachments(feedback_batch)[0]['selectionAction'])
            reject_codes=h.codes(rejected)
            with f.database_module.database() as db,db.cursor() as cur:
                if reject_codes:
                    cur.execute("SELECT g.color_primary FROM fashion_reference_garments g JOIN fashion_reference_looks l ON l.id=g.reference_look_id WHERE CONCAT('DATASET-',l.reference_code,'-',g.item_index) IN ("+','.join(['%s']*len(reject_codes))+')',reject_codes)
                    replacements=cur.fetchall();assert all(p['color_primary'] in LIVELY and p['color_primary']!='SKY_BLUE' for p in replacements),replacements
            assert state(c)['query']['palette']=='LIVELY'
            assert c.call('/preferences')['preferences'],'Member feedback not persisted'
            note('dislike_replacement_keeps_palette',codes=reject_codes,outcome='CONSTRAINED_REPLACEMENT' if reject_codes else 'NO_ELIGIBLE_REPLACEMENT_ASK_BEFORE_RELAXATION',reply=rejected)
            report['status']='PASS';save()
        finally:c.close()
except BaseException as error:
    report['status']='FAILED';report['failure']=str(error)[:3500];save();raise
