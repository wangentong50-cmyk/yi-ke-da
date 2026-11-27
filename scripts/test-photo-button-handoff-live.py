"""Opt-in real member/photo/catalog/color/whole-outfit acceptance on an isolated terminal.
Uses public fixtures only; never replays a customer task. Provider calls are intentional.
"""
import argparse,importlib.util,json,pathlib,time,uuid
ROOT=pathlib.Path(__file__).resolve().parents[1]
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--fixture',type=pathlib.Path,required=True,help='Explicit, inspected public full-clothing test photo')
parser.add_argument('--known-top-color',help='Human-verified public fixture label, used only if the UI asks for confirmation')
parser.add_argument('--search-text',default='保留我照片里的上衣，帮我搭配深色的牛仔裤。')
parser.add_argument('--search-only',action='store_true',help='Verify non-black-primary pants retrieval without submitting whole try-on')
parser.add_argument('--out',type=pathlib.Path,default=ROOT/'target/photo-button-handoff-20261027/live')
args=parser.parse_args()
s=importlib.util.spec_from_file_location('mixed_matrix',ROOT/'scripts/test-search-contract-live-matrix.py')
m=importlib.util.module_from_spec(s);s.loader.exec_module(m)
OUT=args.out;OUT.mkdir(parents=True,exist_ok=True)
report={'checks':{},'steps':[],'usesCustomerSession':False,'fixture':str(args.fixture),'knownFixtureTopColor':args.known_top_color}
def body(value):return (value.get('reply') or value) if isinstance(value,dict) else {}
def text(value):return body(value).get('text') or value.get('message','')
def attachments(value):return body(value).get('attachments') or []
def actions(value):return value.get('actions') or value.get('nextActions') or body(value).get('actions') or []
def save(): (OUT/'report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2,default=str),encoding='utf-8')
def note(name,data=True): report['checks'][name]=data;save();print(name+'=PASS',flush=True)
def step(rid,value): report['steps'].append({'requestId':rid,'text':text(value)[:1400],'images':len(attachments(value))});save()
def send(c,**kwargs):
    rid,value,_=m.send(c,**kwargs);step(rid,value);return rid,value
def request(c,path,body):
    rid=str(uuid.uuid4());value=c.wait(c.call(path,body,request_id=rid));step(rid,value);return rid,value
def own_candidates(c,reply):
    for _ in range(12):
        if attachments(reply):return reply
        choices=[a for a in actions(reply) if a['id'].startswith('OWN_MATCH|')]
        if choices:
            choice=next((a for a in choices if '推荐下' in a['label'] or '保留上装' in a['label']),None)
            assert choice,'No retained upper-garment direction in public fixture'
            reply=c.workflow(choice['id']);continue
        views=c.call('/photo-recognition/current');pending=next((v for v in views if v['status']=='NEEDS_CONFIRMATION'),None)
        if pending:
            top=next(g for g in pending['result']['garments'] if g['category']=='TOP')
            fields=top.get('evidence',{}).get('confirmationFields',[]);assert fields and set(fields)<={'COLOR','CATEGORY'},fields
            if 'COLOR' in fields:assert args.known_top_color,'Supply the human-verified fixture color; never invent a confirmation'
            confirmed=c.call('/photo-recognition/confirm',{'id':pending['id'],'revision':pending['revision'],'requestId':str(uuid.uuid4()),'garmentId':top['anchorId'],'mode':'CONFIRM_FIELDS','color':args.known_top_color if 'COLOR' in fields else None,'category':'TOP' if 'CATEGORY' in fields else None,'fit':None,'pattern':None,'polygon':[]})
            reply=c.wait(c.call('/photo-recognition/continue',{'id':confirmed['id'],'revision':str(confirmed['revision'])}));continue
        direction=next((v for v in views if v['status']=='NEEDS_DIRECTION'),None)
        if direction:
            reply=c.wait(c.call('/photo-recognition/retry',{'id':direction['id'],'revision':str(direction['revision']),'sourceCategory':'TOP'}));continue
        raise AssertionError('Photo workflow has no actionable continuation: '+text(reply))
    raise AssertionError('Photo direction did not reach candidates within the bounded steps')
def catalog_rows(reply):
    rows=[]
    with m.fixtures.database_module.database() as db,db.cursor() as cur:
        for image in attachments(reply):
            action=image.get('selectionAction') or {};code=action.get('candidateId','')
            if not code.startswith('DATASET-'):continue
            reference,index=code[8:].rsplit('-',1)
            cur.execute('SELECT g.category_code,g.sub_category_code,g.color_primary FROM fashion_reference_garments g JOIN fashion_reference_looks l ON l.id=g.reference_look_id WHERE l.reference_code=%s AND g.item_index=%s',(reference,int(index)))
            source=cur.fetchone()
            if source:rows.append((image,source))
    return rows

def workflow(c,action,source=None):
    payload={'actionId':action}
    if action in {'TRY_ON','TRY_ON_PHOTO','TRY_ON_SINGLE','MAKE_BOARD','DISLIKE','LIKE','FIND_COMPANION','BACK_TO_CANDIDATES','MORE_OPTIONS','PREVIOUS_BATCH','NEXT_BATCH','CANCEL_TRY_ON','REPLACE_TRY_ON_PHOTO'}:
        preview=c.call('/actions/prepare',{'actionId':action,'sourceRequestId':source})
        assert not preview['confirmationRequired'],preview
        payload.update(sourceRequestId=source,contextToken=preview['contextToken'],confirmHistorical=False)
    rid,reply=request(c,'/actions/workflow',payload)
    return rid,reply,payload

def search_sheet(c):
    with m.fixtures.database_module.database() as db,db.cursor() as cur:
        cur.execute('SELECT state_json FROM fashion_visual_guide_state WHERE journey_id=%s',(c.journey,));row=cur.fetchone()
        return json.loads(row['state_json']) if row else {}

def verify_dark_nonwhite(c,rid,reply):
    rows=catalog_rows(reply);assert rows,text(reply)
    assert all(row['category_code']=='BOTTOM' and row['color_primary'] not in ['WHITE','OFF_WHITE','CREAM'] and row['sub_category_code'] not in ['SHORTS','DENIM_SHORTS','SKIRT'] for image,row in rows),rows
    events=m.audit(c,rid)
    handoffs=[e['details'] for e in events if e['kind']=='CONFIRMED_SEARCH_HANDOFF'];assert handoffs,'No actual confirmed-sheet handoff'
    assert not any(e['kind']=='MODEL_INPUT' and e['details'].get('role')=='ROUTER' for e in events),'Confirmed button replanned the same conditions'
    plans=[e['details']['plan'] for e in events if e['kind']=='CONFIRMED_SEARCH_HANDOFF']
    colors=plans[0]['constraints']['colors']
    assert any(v['operation']=='EXCLUDE' and v['value']=='WHITE' and v['coverage']=='PRIMARY' for v in colors),colors
    assert any(v['operation']=='INCLUDE' and v['value']=='DARK' and v['matchScope']=='TONE' for v in colors),colors
    ref=plans[0]['references'][0];assert ref['id']==report['originalTopReference'],ref
    assert any(e['kind']=='TOOL_INPUT' for e in events),'No actual retrieval tool executed'
    safe=[e for e in events if e['kind'] in ['CONFIRMED_SEARCH_HANDOFF','SEARCH_VERIFICATION_REUSED','TOOL_INPUT','RETRIEVAL_INPUT','RETRIEVAL_FUNNEL','PHOTO_BUTTON_RETRY_AVAILABLE']]
    (OUT/(rid+'-handoff.json')).write_text(json.dumps(safe,ensure_ascii=False,indent=2,default=str),encoding='utf-8')
    return {'request':rid,'count':len(rows),'rows':[row for image,row in rows],'reference':ref,'colors':colors}

def finish_original_tryon(c,cursor):
    end=time.monotonic()+600;winner=None
    while time.monotonic()<end:
        for event in c.call('/events?after='+str(cursor)):
            if event.get('sourceRequestId')!=report['fittingRequest']:continue
            if event['kind']=='IMAGE':winner=event;break
            assert '图片任务未完成' not in event.get('text',''),event.get('text')
        if winner:break
        time.sleep(2)
    assert winner,'Original try-on failed to return to its own request after color refinement'
    data=c.call(winner['imageUrl'].replace('/api/storefront',''),raw=True);assert len(data)>10000
    (OUT/'original-tryon-result.png').write_bytes(data)
    note('old_tryon_still_completes_at_original_message',{'request':report['fittingRequest'],'task':winner['taskId'],'event':winner['id'],'bytes':len(data)})

with m.fixtures.test_device() as token:
    c=m.h.Client(token)
    try:
        c.start(member=True);report['journey']=c.journey;save()
        consent=c.call('/journeys/'+c.journey+'/photo-consent');c.call('/journeys/'+c.journey+'/photo-consent',{'consentVersion':consent['consentVersion'],'granted':True})
        send(c,image=args.fixture,purpose='REPLACE_PERSON')
        assert c.call('/person-photo')['readyForTryOn'],'Public test person did not pass readiness'
        _,reply=request(c,'/messages/from-current-photo',{'photoId':c.call('/person-photo')['photoId']})
        reply=own_candidates(c,reply);rows=catalog_rows(reply)
        pants=[(image,row) for image,row in rows if row['category_code']=='BOTTOM' and row['sub_category_code'] not in ['SKIRT','SHORTS','DENIM_SHORTS']]
        assert pants,'No selectable pants in public-photo companion results'
        state=search_sheet(c);assert state.get('mainSearch'),'Initial search provenance is missing'
        report['originalTopReference']=state['mainSearch']['plan']['references'][0]['id'];save()
        image,row=pants[0];request(c,'/actions/select',{'action':image['selectionAction']})
        end=time.monotonic()+240;board_id=None
        while time.monotonic()<end:
            state=c.call('/actions/board-state')
            if state.get('state')=='COMPLETE':
                board=c.wait(state)
                if attachments(board):board_id=state['requestId'];step(board_id,board);break
            time.sleep(1)
        assert board_id,'Mixed photo/catalog board did not complete'
        cursor=max([e['id'] for e in c.call('/events')]+[0])
        fitting_id,reply,_=workflow(c,'TRY_ON',board_id);report['fittingRequest']=fitting_id;save()
        with m.fixtures.database_module.database() as db,db.cursor() as cur:
            cur.execute('SELECT r.task_id,r.status FROM agent_plan_receipts r JOIN agent_plans p ON p.plan_id=r.plan_id WHERE p.journey_id=%s AND r.request_id=%s',(c.journey,fitting_id));receipt=cur.fetchone();assert receipt,text(reply)
            report['fittingTask']=receipt['task_id'];save()
        note('real_tryon_submitted_before_color_refinement',{'request':fitting_id,'task':receipt['task_id'],'status':receipt['status']})
        old_source=search_sheet(c)['mainSearch']
        rid,reply=send(c,text_value='找深色系长裤，主色不要白色。')
        options=[a for a in actions(reply) if a['id'].startswith('VISUAL_APPROVE|') and '照片' in a['label']]
        assert len(options)==1,'Expected one owned-photo confirmation button: '+text(reply)
        pending=search_sheet(c)
        assert pending.get('mainSearch')==old_source,'Guide overwrote search provenance'
        note('refine_question_preserves_previous_owned_search_source',{'questionRequest':rid,'sourceRequest':old_source['request']})
        rid,reply,payload=workflow(c,options[0]['id'])
        note('photo_button_after_tryon_preserves_dark_and_primary_white_exclusion',verify_dark_nonwhite(c,rid,reply))
        state=search_sheet(c);assert state['proposals']==[],state['proposals']
        assert '顾客通过界面确认' not in state['query']['intent'],'Backend wrapper polluted the customer intent'
        before=m.audit(c,rid);replayed=c.wait(c.call('/actions/workflow',payload,request_id=rid));after=m.audit(c,rid)
        assert len([e for e in before if e['kind']=='MODEL_INPUT'])==len([e for e in after if e['kind']=='MODEL_INPUT'])
        assert len(attachments(replayed))==len(attachments(reply))
        note('same_button_request_is_idempotent_without_new_model_calls')
        rid,reply=send(c,text_value='搭配我自己的上衣，裤子换成深色系长裤，主色不要白色。')
        note('explicit_own_upper_garment_does_not_bind_catalog_pants_or_repeat_menu',verify_dark_nonwhite(c,rid,reply))
        finish_original_tryon(c,cursor)
        report['passed']=True;save()
    except Exception as error:
        report.update(passed=False,error=type(error).__name__+': '+str(error)[:1800]);save();raise
    finally:
        # A later assertion must not cancel an already-submitted paid task by logging out early.
        if report.get('fittingRequest') and 'old_tryon_still_completes_at_original_message' not in report['checks']:
            try:finish_original_tryon(c,cursor)
            except Exception as completion_error:report['originalTryonError']=str(completion_error)[:1000];save()
        try:c.close()
        finally:save()
