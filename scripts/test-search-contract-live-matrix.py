"""Opt-in real HTTP/model acceptance on isolated test terminals. Never uses customer sessions.

python scripts/test-search-contract-live-matrix.py --suite smoke
python scripts/test-search-contract-live-matrix.py --suite matrix --workers 2
python scripts/test-search-contract-live-matrix.py --suite media
Outputs request IDs and checks, never credentials, cookies or signed image URLs.
"""
import argparse, concurrent.futures, importlib.util, json, mimetypes, pathlib, subprocess, threading, time, uuid, urllib.request
import re

ROOT=pathlib.Path(__file__).resolve().parents[1]
def module(name,file):
    spec=importlib.util.spec_from_file_location(name,ROOT/'scripts'/file)
    value=importlib.util.module_from_spec(spec);spec.loader.exec_module(value);return value
h=module('contract_http','test-storefront-feedback.py')
fixtures=module('contract_fixtures','showcase-test-fixtures.py')
lock=threading.Lock()
CASES=[
    ('color-alternatives-blue-red',['我比较喜欢蓝色和红色，你帮我着重找一下上衣。'], 'item'),
    ('color-alternatives-red-blue',['找红色或者蓝色的上衣，两种颜色都给我看看。'], 'item'),
    ('scene-switch',['我想出去约会。，给我挑挑比较正式一点的吧，就是最好是深色系的衣服，全套都是好好点的差。','你换一。，我想搞那种。，出去。，出去玩放松一下的，比较那种。，欢快一点的穿搭了，就是比较鲜亮一点的，比较有活力的而。','重新给我找一套通勤穿搭，之前约会和鲜亮的要求不再沿用。'], 'outfit'),
    ('white-dark', ['给我选一套穿搭，适合现在的天气，上衣最好白色，下身最好深色裤子。只要一套。','按刚才的条件再给一套。'], 'outfit'),
    ('white-or-blue-jeans',['推荐两套外部穿搭，上衣白色或者蓝色任选一种，裤子必须是牛仔长裤，不要短裤。'], 'outfit'),
    ('blue-white',['推荐一套蓝色上衣配白色长裤的日常穿搭。'], 'outfit'),
    ('light-dark',['给我两套浅色上衣配深色长裤的穿搭。'], 'outfit'),
    ('no-black-top',['推荐一套穿搭，上衣不要黑色，裤子可以黑色。'], 'outfit'),
    ('whole-batch',['给我推荐两套休闲穿搭。'], 'outfit'),
    ('four-bright',['给我四套整体鲜亮的多巴胺穿搭。'], 'outfit'),
    ('indigo',['找一件靛蓝色上衣，没有准确色就给近色替代。'], 'item'),
    ('light-red',['找淡红色上衣，没有就找同色系的替代款。'], 'item'),
    ('mint',['找薄荷绿上衣，当前冷也可以直接展示夏季款，提醒我就好。'], 'item'),
    ('gray-brown',['找灰色或者棕色的长裤。','允许看过的款式，但必须长裤，颜色继续灰色或者棕色。'], 'item'),
    ('shirt-refine',['找白色衬衫。','保持衬衫，换成蓝色。'], 'item'),
    ('slot-colors',['推荐一套白色上衣配棕色长裤的穿搭。','保留白色上衣，只把裤子换成黑色。'], 'outfit'),
    ('black-exclusion',['本次对话推荐上衣都不要黑色。先给我找一件衬衫。','再来几件上衣，其他要求照旧。'], 'item'),
    ('winter',['推荐一套当前武汉天气适合的外部穿搭，上衣浅色，裤子深色。'], 'outfit'),
    ('hoodie-long',['给我一套蓝色卫衣配灰色长裤的休闲穿搭。'], 'outfit'),
    ('polo-jeans',['帮我搭一套白色Polo衫加牛仔裤。'], 'outfit'),
    ('three-slots',['给我搭一套，外套黑色，上衣白色，下装牛仔长裤。'], 'outfit'),
    ('conflict',['只要黑色上衣，同时这件上衣绝对不能有任何黑色。'], 'clarify'),
    ('unknown-hard',['必须只找我说的“月影神秘色”衬衫，不能使用其他颜色替代。'], 'clarify'),
    ('blue-long',['找蓝色牛仔长裤，不要短裤。'], 'item'),
    ('unverifiable-detail',['找蓝色牛仔长裤，不要短裤，也不要破洞。'], 'unsupported'),
    ('plain-white',['找白色纯色上衣，不要印花。'], 'item'),
    ('single-to-outfit',['找一件白色上衣。','换个任务，给我一套深色上衣配浅色裤子的搭配。'], 'mixed'),
    ('outfit-to-single',['给我一套白色上衣配黑色裤子的搭配。','另找单件棕色长裤，不沿用刚才的颜色要求。'], 'mixed'),
]

def text(result):return result.get('reply',result).get('text',result.get('message',''))
def actions(result):return result.get('actions',result.get('nextActions',result.get('reply',{}).get('actions',[])))
def send(c,text_value='',scenario='',image=None,purpose=None,quote=None,request_id=None):
    boundary='Contract'+uuid.uuid4().hex;parts=[]
    fields={'text':text_value,'scenarioId':scenario,'photoPurpose':purpose,'imageQuote':json.dumps(quote) if quote else None}
    for name,value in fields.items():
        if value:parts.append(f'--{boundary}\r\nContent-Disposition: form-data; name="{name}"\r\n\r\n{value}\r\n'.encode())
    if image:
        source=pathlib.Path(image);media_type=mimetypes.guess_type(source.name)[0] or 'application/octet-stream'
        parts.append(f'--{boundary}\r\nContent-Disposition: form-data; name="images"; filename="public-fixture{source.suffix}"\r\nContent-Type: {media_type}\r\n\r\n'.encode()+source.read_bytes()+b'\r\n')
    parts.append(f'--{boundary}--\r\n'.encode());started=time.monotonic()
    queued=c.call('/messages',b''.join(parts),content_type='multipart/form-data; boundary='+boundary,request_id=request_id)
    rid=queued.get('requestId',queued.get('sourceRequestId',request_id or ''));result=c.wait(queued)
    return rid,result,round(time.monotonic()-started,3)

def audit(c,rid):
    if not rid:return []
    return [{'kind':d['kind'],'details':d.get('snapshot',{}).get('details',d.get('snapshot',{}))} for d in c.call('/decisions/'+rid)]

def observed_primary_families(coverage,families):
    # SOFT preferences legitimately have no strict-match target label. Verify the
    # clothes actually displayed, never infer coverage from a missing label or a secondary accent.
    return {families.get(v.get('primary',''),v.get('primary','')) for v in coverage.get('after',[]) if v.get('mode')!='SECONDARY'}

def published_color_families():
    source=(ROOT/'src/main/java/com/example/ykdsummer/fashion/domain/FashionColorTaxonomy.java').read_text(encoding='utf-8')
    families=dict(re.findall(r'add\("([A-Z_]+)","([A-Z_]+)"',source))
    with fixtures.database_module.database() as db,db.cursor() as cur:
        cur.execute('SELECT payload_json FROM fashion_color_palette_versions WHERE revision=(SELECT revision FROM fashion_color_palette_state WHERE id=1)')
        row=cur.fetchone()
    if row:families.update({code:value['family'] for code,value in json.loads(row['payload_json']).get('shades',{}).items()})
    return families
def inspect(c,rid,result,kind,require_images=True):
    events=audit(c,rid);images=h.attachments(result)
    assert not any(s in text(result) for s in ['核验暂未完成','未能通过核验','颜色条件还没整理清楚','各部位的找款条件整理完整','AI 没有响应']),text(result)
    if kind=='clarify':
        assert not images, 'Contradictory/unknown hard requirement must not silently retrieve'
    elif kind=='unsupported':
        assert not images,'An unsupported hard feature must not be silently ignored'
        requirement=next((e['details'].get('query',{}).get('unverifiable','') for e in events if e['kind']=='GUIDE_SEMANTICS' and e['details'].get('query',{}).get('unverifiable')), '')
        assert requirement and '破洞' in requirement and actions(result),'The missing attribute needs a specific explanation and an explicit choice'
        assert '核实' in text(result) or '验证' in text(result),text(result)
    elif require_images:
        if not images:
            rejected=next((e['details'].get('reasons',{}) for e in events if e['kind']=='FILTER_REJECTIONS'),{})
            if rejected.get('COLOR_POLICY_OR_UNKNOWN_EVIDENCE',0)>0 and any(e['kind']=='RETRIEVAL_FUNNEL' for e in events):
                return {'requestId':rid,'text':text(result),'imageCount':0,'classification':'INSUFFICIENT_VERIFIED_COLOR_DATA','rejected':rejected,'modelInputs':sum(e['kind']=='MODEL_INPUT' for e in events)}
            empty_slots=[e['details'] for e in events if e['kind']=='OUTFIT_SLOT_RETRIEVAL' and not e['details'].get('qualified') and not e['details'].get('scanLimited') and e['details'].get('structuredScans')]
            if kind=='outfit' and empty_slots and any(s in text(result) for s in ['没有找到','没能找到','没找到','暂时没有']):
                return {'requestId':rid,'text':text(result),'imageCount':0,'classification':'NO_ELIGIBLE_SLOT_DATA','emptySlots':empty_slots,'modelInputs':sum(e['kind']=='MODEL_INPUT' for e in events)}
        assert images,text(result)
        assert all(a.get('selectionRank',0)>0 and a.get('selectionAction') for a in images),'Displayed candidates lack selection identity'
        if kind=='outfit':assert all(a['selectionAction']['type']=='EXTERNAL_OUTFIT' for a in images)
    return {'requestId':rid,'text':text(result),'imageCount':len(images),'selectionTypes':list({a.get('selectionAction',{}).get('type','') for a in images}),
            'modelInputs':sum(e['kind']=='MODEL_INPUT' for e in events),'contractFailures':[e['details'] for e in events if e['kind']=='MODEL_CONTRACT_FAILURE'],
            'toolInputs':[e['details'] for e in events if e['kind']=='TOOL_INPUT']}

def run_case(token,case):
    name,steps,kind=case;c=h.Client(token);row={'name':name,'kind':kind,'steps':[]}
    try:
        c.start();row['journey']=c.journey
        for index,step in enumerate(steps):
            actual=kind
            if kind=='mixed':actual=('item' if name.startswith('single') else 'outfit') if index==0 else ('outfit' if name.startswith('single') else 'item')
            if name=='slot-colors' and index>0:actual='companion'
            rid,result,elapsed=send(c,step);row['steps'].append({'requestId':rid,'text':text(result),'seconds':elapsed})
            if name=='slot-colors' and index>0 and not h.attachments(result):
                # A generic "white top" can legitimately require confirming which selected
                # garment to retain. Exercise that offered continuation; do not treat the
                # clarification as a completed search or accept an arbitrary empty result.
                choices=[a for a in actions(result) if a.get('label','').startswith('搭')]
                # The current UI also offers "其他／重新描述"; that escape action
                # does not create a second possible garment or authorize an arbitrary choice.
                assert len(choices)==1 and any('单独挑' in a.get('label','') for a in actions(result)),text(result)
                row.setdefault('confirmations',[]).append({'requestId':rid,'text':text(result),'chosenLabel':choices[0]['label']})
                queued=c.call('/actions/workflow',{'actionId':choices[0]['id']});rid=queued['requestId'];result=c.wait(queued)
            checked=inspect(c,rid,result,actual);checked['seconds']=elapsed;row['steps'][-1]=checked
            if name.startswith('color-alternatives-'):
                events=audit(c,rid);coverage=[e['details'] for e in events if e['kind']=='COLOR_ALTERNATIVE_COVERAGE']
                assert coverage,'No final color-alternative coverage was recorded'
                observed=observed_primary_families(coverage[-1],published_color_families())
                assert {'BLUE','RED'}<=observed,'An available primary color branch disappeared from the final page'
                checked['observedPrimaryFamilies']=sorted(observed)
                checked['colorCoverage']=coverage[-1]
            if name=='scene-switch':
                events=audit(c,rid)
                assert not any(e['kind']=='MODEL_INPUT' and e['details'].get('role')=='GUIDE_PHOTO_REQUIREMENTS' for e in events),'Outfit occasion change incorrectly entered photo-only requirements'
                policies=[e['details'].get('constraints',[]) for e in events if e['kind']=='COLOR_POLICY']
                checked['activeColors']=policies[-1] if policies else []
                if index>0:
                    assert policies,'Scene switch did not reach an executable color policy'
                    assert not any(p.get('value')=='DARK' and p.get('operation')=='INCLUDE' and p.get('lifetime')=='TARGET' for p in policies[-1]),'Old dark date target survived the switch'
                    output=[e['details'].get('output','') for e in events if e['kind']=='MODEL_OUTPUT' and e['details'].get('role')=='ROUTER']
                    plan=json.loads(output[-1]);checked['latestPlan']=plan
                    assert not any(p.get('attribute')=='STYLE' and p.get('value')=='FORMAL' for slot in plan.get('constraints',{}).get('garments',[]) for p in slot.get('predicates',[])),'Old formal date style survived the switch'
                    tool_args=[e['details'].get('arguments',{}) for e in events if e['kind']=='TOOL_INPUT' and e['details'].get('tool')=='find_external_outfits']
                    assert tool_args,'Scene switch never executed outfit retrieval'
                    # The second utterance can mean a relaxed date. Only the third explicitly
                    # cancels that occasion; do not force a semantic guess in the test oracle.
                    if index==2:assert all(a.get('occasionTag')!='DATE' for a in tool_args),'Explicitly cancelled date occasion survived the switch'
            if name=='slot-colors' and index==0:
                selected=c.wait(c.call('/actions/select',{'action':h.attachments(result)[0]['selectionAction']}))
                assert selected.get('accepted'),text(selected)
                latest_board(c,selected)
        row['passed']=True
    except Exception as exc:row.update(passed=False,error=str(exc)[:1600])
    finally:
        try:c.close()
        except Exception:pass
    return row

def isolated_case(case):
    # A physical storefront terminal intentionally permits one active customer at a time.
    # Parallel acceptance cases must therefore have different devices, not just different cookies.
    with fixtures.test_device() as token:return run_case(token,case)

def latest_board(c,selection):
    if selection.get('backgroundRequestId'):
        c.wait({'requestId':selection['backgroundRequestId']})
    until=time.monotonic()+180
    while time.monotonic()<until:
        for t in reversed(c.call('/timeline')):
            if t.get('role')=='assistant' and t.get('attachments') and any(a['id'] in ['TRY_ON','TRY_ON_PHOTO'] for a in t.get('actions',[])):return t
        time.sleep(1)
    raise AssertionError('Selected outfit board did not offer try-on')

def generated(c,after,out,label):
    until=time.monotonic()+720;last=0
    while time.monotonic()<until:
        for event in c.call('/events?after='+str(after)):
            if event.get('kind')=='IMAGE':
                data=c.call(event['imageUrl'].removeprefix('/api/storefront'),raw=True);assert len(data)>1000
                target=out/(label+'.png');target.write_bytes(data)
                return {'eventId':event['id'],'taskId':event.get('taskId'),'sourceRequestId':event.get('sourceRequestId'),'bytes':len(data),'path':str(target),'actions':event.get('actions',[])}
        if time.monotonic()-last>20:print('WAIT_IMAGE '+label,flush=True);last=time.monotonic()
        time.sleep(2)
    raise AssertionError('Generated image timeout: '+label)

def media_case(token,out):
    c=h.Client(token);row={'name':'real-outfit-selection-and-tryon','steps':[]}
    try:
        c.start();row['journey']=c.journey
        rid,result,_=send(c,'给我两套白色上衣配深色裤子的搭配。');row['steps'].append(inspect(c,rid,result,'outfit'))
        selected=c.wait(c.call('/actions/select',{'action':h.attachments(result)[-1]['selectionAction']}));assert selected.get('accepted'),text(selected)
        board=latest_board(c,selected);row['selectedBoardRequest']=board['requestId']
        back=c.workflow('BACK_TO_CANDIDATES',source_request_id=board['requestId']);assert len(h.attachments(back))==len(h.attachments(result))
        selected=c.wait(c.call('/actions/select',{'action':h.attachments(back)[0]['selectionAction']}));board=latest_board(c,selected)
        consent=c.call('/journeys/'+c.journey+'/photo-consent');c.call('/journeys/'+c.journey+'/photo-consent',{'consentVersion':consent['consentVersion'],'granted':True})
        cursor=max([e['id'] for e in c.call('/events')]+[0])
        try_action=next(a['id'] for a in board.get('actions',[]) if a['id'] in ['TRY_ON','TRY_ON_PHOTO'])
        waiting=c.workflow(try_action,source_request_id=board['requestId']);row['tryOnStart']=text(waiting)
        if try_action=='TRY_ON_PHOTO' or any(a['id']=='TRY_ON_PHOTO' for a in actions(waiting)) or '照片' in text(waiting):
            photo_rid,photo,_=send(c,'这是试穿人物照片',image=ROOT/'target/kiosk-public-person.jpg',purpose='TRY_ON');row['photoRequest']=photo_rid;row['photoReply']=text(photo)
        row['generated']=generated(c,cursor,out,'whole-outfit-real')
        event=row['generated'];selector={'requestId':event['sourceRequestId'],'role':'assistant','index':0,'eventId':event['eventId']}
        quoted=c.call('/image-quotes/prepare',selector);assert quoted.get('selector')
        cursor=max([e['id'] for e in c.call('/events')]+[0])
        quote_rid,quote_result,_=send(c,'以引用的试穿结果为准，保留人物、姿势和裤子，只把上衣换成蓝色，直接生成修改后的图片。',quote=quoted['selector'])
        row['quoteRequest']=quote_rid;row['quoteReply']=text(quote_result);row['quoteGenerated']=generated(c,cursor,out,'quoted-result-real')
        assert not any(s in text(quote_result) for s in ['没有成功提交','未能提交','没能提交']),text(quote_result)
        cookies=[{'name':v.name,'value':v.value,'domain':v.domain,'path':v.path,'httpOnly':v.has_nonstandard_attr('HttpOnly'),'secure':v.secure,'expires':v.expires or -1} for v in c.jar]
        browser=subprocess.run([r'D:\Nodejs\node.exe',str(ROOT/'scripts/probe-storefront-contract-ui.cjs')],input=json.dumps({'cookies':cookies,'out':str(out)}),text=True,capture_output=True,cwd=ROOT,timeout=120)
        assert browser.returncode==0,browser.stderr[-1500:];row['browser']=json.loads(browser.stdout)
        row['passed']=True
    except Exception as exc:row.update(passed=False,error=str(exc)[:2000])
    finally:
        try:c.close()
        except Exception:pass
    return row

def memory_case(token):
    c=h.Client(token);row={'name':'member-long-term-and-temporary-scopes','steps':[]}
    try:
        c.start(member=True);row['journey']=c.journey
        rid,result,_=send(c,'请记住长期偏好：以后不要给我推荐黑色衬衫，只针对衬衫，其他衣服不受影响。')
        row['steps'].append({'requestId':rid,'text':text(result)})
        prefs=c.call('/preferences')['preferences'];assert any(p.get('scopeCode')=='SHIRT' and p.get('dimensionCode')=='COLOR' and p.get('valueCode')=='BLACK' for p in prefs),prefs
        rid,result,_=send(c,'只是本次找裤子不要棕色，帮我找几条长裤。裤子这个限制不要保存成长期偏好。')
        row['steps'].append({'requestId':rid,'text':text(result)})
        prefs=c.call('/preferences')['preferences'];assert not any(p.get('scopeCode') in ['PANTS','BOTTOM'] and p.get('valueCode')=='BROWN' for p in prefs),prefs
        assert any(p.get('scopeCode')=='SHIRT' and p.get('valueCode')=='BLACK' for p in prefs)
        rid,result,_=send(c,'删除刚才保存的长期偏好“不要黑色衬衫”，以后不需要保留这条限制。')
        row['steps'].append({'requestId':rid,'text':text(result)})
        prefs=c.call('/preferences')['preferences'];assert not any(p.get('scopeCode')=='SHIRT' and p.get('valueCode')=='BLACK' for p in prefs),prefs
        rid,result,_=send(c,'换一个新任务，找蓝色牛仔裤，不再使用刚才本次裤子的棕色限制。')
        row['steps'].append(inspect(c,rid,result,'item'));row['passed']=True
    except Exception as exc:row.update(passed=False,error=str(exc)[:1600])
    finally:
        try:c.close()
        except Exception:pass
    return row

def guard_case(token,out):
    c=h.Client(token);row={'name':'idempotency-ownership-and-browser','steps':[]}
    try:
        c.start();row['journey']=c.journey;rid=str(uuid.uuid4())
        _,result,_=send(c,'给我四套白色上衣配深色长裤的日常搭配。',request_id=rid)
        row['steps'].append(inspect(c,rid,result,'outfit'));before=sum(e['kind']=='MODEL_INPUT' for e in audit(c,rid))
        _,duplicate,_=send(c,'给我四套白色上衣配深色长裤的日常搭配。',request_id=rid)
        assert h.attachments(duplicate)==h.attachments(result),'Idempotent response changed candidates'
        assert sum(e['kind']=='MODEL_INPUT' for e in audit(c,rid))==before,'Duplicate request re-ran paid models'
        assistant=[t for t in c.call('/timeline') if t.get('role')=='assistant' and t.get('requestId')==rid]
        assert len(assistant)==1,'Duplicate response was appended to history'
        try:
            send(c,'另一条不同的请求',request_id=rid);raise RuntimeError('Conflicting reused request ID was accepted')
        except AssertionError as error:assert any(code in str(error) for code in ['HTTP 409','HTTP 400']),str(error)
        with fixtures.test_device() as second_token:
            other=h.Client(second_token)
            try:
                other.start()
                try:
                    chosen=other.wait(other.call('/actions/select',{'action':h.attachments(result)[0]['selectionAction']}))
                    assert not chosen.get('accepted'),'Another user selected an unowned recommendation'
                except AssertionError as error:assert any(code in str(error) for code in ['409','400','403']),str(error)
            finally:other.close()
        cookies=[{'name':v.name,'value':v.value,'domain':v.domain,'path':v.path,'httpOnly':v.has_nonstandard_attr('HttpOnly'),'secure':v.secure,'expires':v.expires or -1} for v in c.jar]
        browser=subprocess.run([r'D:\Nodejs\node.exe',str(ROOT/'scripts/probe-storefront-contract-ui.cjs')],input=json.dumps({'cookies':cookies,'out':str(out)}),text=True,capture_output=True,cwd=ROOT,timeout=120)
        assert browser.returncode==0,browser.stderr[-1500:]
        row.update(browser=json.loads(browser.stdout),duplicateModelCalls=0,ownershipBlocked=True,passed=True)
    except Exception as exc:row.update(passed=False,error=str(exc)[:2000])
    finally:
        try:c.close()
        except Exception:pass
    return row

def ownphoto_case(token):
    c=h.Client(token);row={'name':'own-photo-kept-bottom-and-light-top','steps':[]}
    try:
        c.start();row['journey']=c.journey
        consent=c.call('/journeys/'+c.journey+'/photo-consent');c.call('/journeys/'+c.journey+'/photo-consent',{'consentVersion':consent['consentVersion'],'granted':True})
        rid,reply,_=send(c,image=ROOT/'target/kiosk-public-person.jpg');row['steps'].append({'requestId':rid,'text':text(reply),'actions':actions(reply)})
        keep=next((a for a in actions(reply) if a['id'].startswith('OWN_MATCH|') and '推荐上' in a['label']),None)
        if keep:options=c.workflow(keep['id'])
        else:
            views=c.call('/photo-recognition/current');direction=next((v for v in views if v['status']=='NEEDS_DIRECTION'),None)
            assert direction,'No owned photo direction or clothing choices were offered'
            options=c.wait(c.call('/photo-recognition/retry',{'id':direction['id'],'revision':str(direction['revision']),'sourceCategory':'BOTTOM'}))
            row['directionReply']=text(options)
            for _ in range(3):
                if h.attachments(options):break
                pending=next((v for v in c.call('/photo-recognition/current') if v['status']=='NEEDS_CONFIRMATION'),None)
                assert pending,text(options)
                garments=pending['result']['garments'];bottom=next(g for g in garments if g['category']=='BOTTOM')
                fields=bottom.get('evidence',{}).get('confirmationFields',[])
                assert fields and set(fields)<={'COLOR','CATEGORY'},fields
                decision={'id':pending['id'],'revision':pending['revision'],'requestId':str(uuid.uuid4()),'garmentId':bottom['anchorId'],'mode':'CONFIRM_FIELDS','color':'BLACK' if 'COLOR' in fields else None,'category':'BOTTOM' if 'CATEGORY' in fields else None,'fit':None,'pattern':None,'polygon':[]}
                confirmed=c.call('/photo-recognition/confirm',decision)
                options=c.wait(c.call('/photo-recognition/continue',{'id':confirmed['id'],'revision':str(confirmed['revision'])}))
        assert h.attachments(options),text(options)
        row['initialCount']=len(h.attachments(options))
        rid,reply,_=send(c,'继续保留我照片里的黑色长裤，只推荐浅色上衣。')
        row['steps'].append({'requestId':rid,'text':text(reply),'imageCount':len(h.attachments(reply))})
        assert all(a.get('selectionAction',{}).get('type') in ['TEMPORARY_EXTERNAL_CANDIDATE','EXTERNAL_COMPANION'] for a in h.attachments(reply)), 'Own photograph anchor was lost'
        events=audit(c,rid);row['sourceEvidence']=[e for e in events if e['kind'] in ['RECOMMENDATION_CONTEXT','PHOTO_CONFIRMATION_HANDOFF','PHOTO_ANCHOR_BOUND','COLOR_POLICY','RETRIEVAL_CONDITIONS']]
        anchors=[e['details'] for e in events if e['kind']=='PHOTO_ANCHOR_BOUND']
        assert anchors and anchors[-1].get('target',{}).get('category')=='TOP','Confirmed photo anchor or requested top was lost'
        conditions=[v for e in events if e['kind']=='RETRIEVAL_CONDITIONS' for v in e['details'].get('conditions',[])]
        assert any(v.get('category')=='TOP' and v.get('value')=='LIGHT' and v.get('operation')=='INCLUDE' and v.get('strength')=='HARD' for v in conditions),'Light-top filter was not actually executed'
        if not h.attachments(reply):
            rejected=next((e['details'].get('reasons',{}) for e in events if e['kind']=='FILTER_REJECTIONS'),{})
            assert rejected.get('COLOR_POLICY_OR_UNKNOWN_EVIDENCE',0)>0 and any(e['kind']=='RETRIEVAL_FUNNEL' for e in events),text(reply)
            assert any(a.get('id','').startswith('PHOTO_MATCH_CONTINUE|') for a in actions(reply)),'Safe empty result lost its exact photo retry action'
            row.update(classification='INSUFFICIENT_VERIFIED_COLOR_DATA',rejected=rejected)
        row['passed']=True
    except Exception as exc:row.update(passed=False,error=type(exc).__name__+': '+str(exc)[:2000])
    finally:
        try:c.close()
        except Exception:pass
    return row

def main():
    parser=argparse.ArgumentParser();parser.add_argument('--suite',choices=['smoke','matrix','media','memory','guard','ownphoto'],default='smoke');parser.add_argument('--workers',type=int,default=2);parser.add_argument('--case',default='');parser.add_argument('--out',type=pathlib.Path,default=ROOT/'target/search-contract-live-20261024');args=parser.parse_args()
    args.out.mkdir(parents=True,exist_ok=True);report={'suite':args.suite,'source':'REAL_LOCAL_HTTP_AND_PROVIDER_API','cases':[]}
    ready=time.monotonic()+40
    while True:
        try:
            with urllib.request.urlopen('http://127.0.0.1:8092/actuator/health',timeout=3) as response:
                if json.load(response).get('status')=='UP':break
        except Exception:
            if time.monotonic()>=ready:raise
        time.sleep(.5)
    def save(row):
        with lock:
            report['cases'].append(row);(args.out/(args.suite+'-report.json')).write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8')
            print(('PASS ' if row.get('passed') else 'FAIL ')+row['name']+(' '+row.get('error','')[:260]),flush=True)
    if args.suite in ['media','memory','guard','ownphoto']:
        with fixtures.test_device() as token:save(media_case(token,args.out) if args.suite=='media' else guard_case(token,args.out) if args.suite=='guard' else ownphoto_case(token) if args.suite=='ownphoto' else memory_case(token))
    else:
        cases=CASES[:1] if args.suite=='smoke' else CASES
        if args.case:cases=[c for c in CASES if args.case in c[0]]
        with concurrent.futures.ThreadPoolExecutor(max_workers=max(1,min(args.workers,3))) as executor:
            for row in executor.map(isolated_case,cases):save(row)
    failures=sum(not c.get('passed') for c in report['cases']);print(json.dumps({'cases':len(report['cases']),'failed':failures}),flush=True)
    return int(failures>0)
if __name__=='__main__':raise SystemExit(main())
