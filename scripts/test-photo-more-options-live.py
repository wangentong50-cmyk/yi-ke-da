"""Opt-in public-fixture acceptance of photo companion refreshes on an isolated terminal."""
import argparse, importlib.util, json, pathlib, time, uuid
ROOT=pathlib.Path(__file__).resolve().parents[1]
p=argparse.ArgumentParser(description=__doc__)
p.add_argument('--fixture',type=pathlib.Path,required=True)
p.add_argument('--known-top-color',required=True)
p.add_argument('--out',type=pathlib.Path,required=True)
p.add_argument('--try-on',action='store_true',help='Submit one real paid fitting, wait for its original result')
a=p.parse_args();a.out.mkdir(parents=True,exist_ok=True)
s=importlib.util.spec_from_file_location('matrix',ROOT/'scripts/test-search-contract-live-matrix.py');m=importlib.util.module_from_spec(s);s.loader.exec_module(m)
report={'checks':{},'steps':[],'usesCustomerSession':False};cursor=0
def save(): (a.out/'report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2,default=str),encoding='utf-8')
def body(v):return v.get('reply') or v
def text(v):return body(v).get('text') or v.get('message','')
def images(v):return body(v).get('attachments') or []
def actions(v):return v.get('actions') or v.get('nextActions') or body(v).get('actions') or []
def step(r,v):report['steps'].append({'request':r,'text':text(v),'images':len(images(v))});save()
def req(c,path,payload):
    r=str(uuid.uuid4());v=c.wait(c.call(path,payload,request_id=r));step(r,v);return r,v
def sheet(c):
    with m.fixtures.database_module.database() as db,db.cursor() as cur:
        cur.execute('SELECT state_json FROM fashion_visual_guide_state WHERE journey_id=%s',(c.journey,));return json.loads(cur.fetchone()['state_json'])
def last_source(c):
    with m.fixtures.database_module.database() as db,db.cursor() as cur:
        cur.execute("SELECT request_id FROM storefront_web_timeline WHERE journey_id=%s AND role='assistant' ORDER BY id DESC LIMIT 1",(c.journey,));return cur.fetchone()['request_id']
def workflow(c,action,source):
    preview=c.call('/actions/prepare',{'actionId':action,'sourceRequestId':source});assert not preview['confirmationRequired'],preview
    payload={'actionId':action,'sourceRequestId':source,'contextToken':preview['contextToken'],'confirmHistorical':False}
    r,v=req(c,'/actions/workflow',payload);return r,v,payload
def own_candidates(c,v):
    for _ in range(12):
        if images(v):return v
        choice=next((x for x in actions(v) if x['id'].startswith('OWN_MATCH|') and ('推荐下' in x['label'] or '保留上装' in x['label'])),None)
        if choice:v=c.workflow(choice['id']);continue
        views=c.call('/photo-recognition/current');pending=next((x for x in views if x['status']=='NEEDS_CONFIRMATION'),None)
        if pending:
            top=next(g for g in pending['result']['garments'] if g['category']=='TOP');fields=top.get('evidence',{}).get('confirmationFields',[])
            assert fields and set(fields)<={'COLOR','CATEGORY'},fields
            ready=c.call('/photo-recognition/confirm',{'id':pending['id'],'revision':pending['revision'],'requestId':str(uuid.uuid4()),'garmentId':top['anchorId'],'mode':'CONFIRM_FIELDS','color':a.known_top_color if 'COLOR' in fields else None,'category':'TOP' if 'CATEGORY' in fields else None,'fit':None,'pattern':None,'polygon':[]})
            v=c.wait(c.call('/photo-recognition/continue',{'id':ready['id'],'revision':str(ready['revision'])}));continue
        direction=next((x for x in views if x['status']=='NEEDS_DIRECTION'),None)
        if direction:v=c.wait(c.call('/photo-recognition/retry',{'id':direction['id'],'revision':str(direction['revision']),'sourceCategory':'TOP'}));continue
        raise AssertionError('No safe owned-photo continuation: '+text(v))
    raise AssertionError('Photo workflow exceeded bounded steps')
def note(name,data):report['checks'][name]=data;save();print(name+'=PASS',flush=True)
def catalog_rows(v):
    rows=[]
    with m.fixtures.database_module.database() as db,db.cursor() as cur:
        for image in images(v):
            code=image.get('selectionAction',{}).get('candidateId','');assert code.startswith('DATASET-'),code
            reference,index=code[8:].rsplit('-',1)
            cur.execute('SELECT g.category_code,g.sub_category_code,g.color_primary FROM fashion_reference_garments g JOIN fashion_reference_looks l ON l.id=g.reference_look_id WHERE l.reference_code=%s AND g.item_index=%s',(reference,int(index)))
            row=cur.fetchone();assert row;rows.append(row)
    return rows
def refresh(c,source,name,light=False):
    before=sheet(c);r,v,payload=workflow(c,'MORE_OPTIONS',source);events=m.audit(c,r);after=sheet(c)
    hand=next((e['details'] for e in events if e['kind']=='PHOTO_BATCH_HANDOFF'),None);assert hand,'No deterministic batch handoff: '+text(v)
    assert not any(e['kind']=='MODEL_INPUT' and e['details'].get('role')=='ROUTER' for e in events),'Refresh reparsed the conditions'
    tool=[e for e in events if e['kind']=='TOOL_INPUT' and e['details'].get('tool')=='search_temporary_garment_candidates']
    # TOOL_INPUT payloads vary across trace adapters; the confirmed execution and delivery receipt are authoritative too.
    assert tool or any(e['kind']=='TEMPORARY_CANDIDATE_DELIVERY' for e in events),'No retrieval executed: '+text(v)
    plan=next(e['details']['plan'] for e in events if e['kind']=='CONFIRMED_SEARCH_HANDOFF')
    assert plan['references'][0]['id']==report['ownReference'];assert after['query']==before['query'],(before['query'],after['query'])
    assert after['mainSearch']['plan']['constraints']['colors']==before['mainSearch']['plan']['constraints']['colors'],'Color policy changed'
    if light:
        assert any(x['value']=='LIGHT' and x['operation']=='INCLUDE' and x['lifetime']=='TARGET' for x in plan['constraints']['colors']),plan
        assert 'DARK' in after['query'].get('excluded',{}).get('COLOR_TONE',[]) or any(x['value']=='DARK' and x['operation']=='EXCLUDE' for x in plan['constraints']['colors']),after
        assert all(x['value']!='FULL_LENGTH' for g in plan['constraints']['garments'] for x in g['predicates']),'Invented length'
    rows=catalog_rows(v)
    if light:
        assert all(x['category_code']=='BOTTOM' and x['sub_category_code'] not in {'SHORTS','DENIM_SHORTS','SKIRT'} for x in rows),rows
        assert all(x['color_primary'].startswith('LIGHT_') or x['color_primary'] in {'WHITE','OFF_WHITE','CREAM','IVORY','LIGHT_GRAY','LIGHT_GREY','LIGHT_BLUE','LIGHT_PINK'} for x in rows),rows
    codes=[x.get('selectionAction',{}).get('candidateId') for x in images(v) if x.get('selectionAction')]
    assert not set(codes)&set(report.get('seen',[])),codes
    report.setdefault('seen',[]).extend(codes)
    assert any(x['id']=='MORE_OPTIONS' for x in actions(v)),actions(v)
    count=len([e for e in events if e['kind']=='MODEL_INPUT']);replay=c.wait(c.call('/actions/workflow',payload,request_id=r));assert len(images(replay))==len(images(v))
    assert len([e for e in m.audit(c,r) if e['kind']=='MODEL_INPUT'])==count,'Replay made new model calls'
    safe=[e for e in events if e['kind'] in {'PHOTO_BATCH_HANDOFF','CONFIRMED_SEARCH_HANDOFF','SEARCH_VERIFICATION_REUSED','TOOL_INPUT','TEMPORARY_CANDIDATE_DELIVERY','RETRIEVAL_FUNNEL'}]
    (a.out/(r+'-handoff.json')).write_text(json.dumps(safe,ensure_ascii=False,indent=2,default=str),encoding='utf-8')
    note(name,{'request':r,'count':len(codes),'catalogRows':rows,'query':after['query'],'plan':plan,'idempotent':True});return r,v
def board(c,v):
    candidate=next(x for x in images(v) if x.get('selectionAction'));req(c,'/actions/select',{'action':candidate['selectionAction']})
    end=time.monotonic()+240
    while time.monotonic()<end:
        state=c.call('/actions/board-state')
        if state.get('state')=='COMPLETE':
            result=c.wait(state)
            if images(result):step(state['requestId'],result);return state['requestId'],result
        time.sleep(1)
    raise AssertionError('Board did not complete')
def finish(c):
    end=time.monotonic()+600
    while time.monotonic()<end:
        for e in c.call('/events?after='+str(cursor)):
            if e.get('sourceRequestId')!=report['fittingRequest']:continue
            assert '图片任务未完成' not in e.get('text',''),e.get('text')
            if e['kind']=='IMAGE':
                data=c.call(e['imageUrl'].replace('/api/storefront',''),raw=True);assert len(data)>10000
                (a.out/'original-tryon.png').write_bytes(data);note('original_tryon_completes',{'request':e['sourceRequestId'],'task':e['taskId'],'event':e['id']});return
        time.sleep(2)
    raise AssertionError('Original fitting did not return')
with m.fixtures.test_device() as token:
    c=m.h.Client(token)
    try:
        c.start(member=True);report['journey']=c.journey;save()
        consent=c.call('/journeys/'+c.journey+'/photo-consent');c.call('/journeys/'+c.journey+'/photo-consent',{'consentVersion':consent['consentVersion'],'granted':True})
        r,v,_=m.send(c,image=a.fixture,purpose='REPLACE_PERSON');step(r,v)
        r,v=req(c,'/messages/from-current-photo',{'photoId':c.call('/person-photo')['photoId']});v=own_candidates(c,v)
        state=sheet(c);report['ownReference']=state['mainSearch']['plan']['references'][0]['id'];report['seen']=[x.get('selectionAction',{}).get('candidateId') for x in images(v)];save()
        r,v=refresh(c,last_source(c),'before_selection');assert images(v),text(v)
        r,v,_=m.send(c,text_value='搭配我自己的上衣，找浅色的裤子，不要深色。');step(r,v)
        if not images(v):
            choice=next(x for x in actions(v) if x['id'].startswith('VISUAL_APPROVE|') and '照片' in x['label']);r,v=req(c,'/actions/workflow',{'actionId':choice['id']})
        assert images(v),text(v)
        # New light-only search may legitimately reuse candidates shown under the previous unconstrained target.
        report['seen']=[x.get('selectionAction',{}).get('candidateId') for x in images(v)];save()
        bid,b=board(c,v);r,v=refresh(c,bid,'after_selection_and_board',True)
        if a.try_on:
            assert images(v),'Need a new qualifying candidate for fitting; no conditions are relaxed'
            bid,b=board(c,v);cursor=max([x['id'] for x in c.call('/events')]+[0]);r,v,_=workflow(c,'TRY_ON',bid);report['fittingRequest']=r;save()
            r,v=refresh(c,bid,'during_original_tryon',True);finish(c)
            # Current refresh response is the owned source of the next MORE_OPTIONS button, even when no new stock remains.
            refresh(c,r,'after_original_tryon',True)
        report['passed']=True;save()
    except Exception as error:report.update(passed=False,error=type(error).__name__+': '+str(error)[:1500]);save();raise
    finally:
        if report.get('fittingRequest') and 'original_tryon_completes' not in report['checks']:
            try:finish(c)
            except Exception as error:report['fittingCompletionError']=str(error)[:1000];save()
        c.close();save()
