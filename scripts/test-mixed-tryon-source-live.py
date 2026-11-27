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
parser.add_argument('--out',type=pathlib.Path,default=ROOT/'target/mixed-tryon-source-fix-20261026/live')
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

with m.fixtures.test_device() as token:
    c=m.h.Client(token)
    try:
        c.start(member=True);report['journey']=c.journey;save()
        consent=c.call('/journeys/'+c.journey+'/photo-consent');c.call('/journeys/'+c.journey+'/photo-consent',{'consentVersion':consent['consentVersion'],'granted':True})
        send(c,image=args.fixture,purpose='REPLACE_PERSON')
        photo=c.call('/person-photo');assert photo['available'],photo
        if not args.search_only:assert photo['readyForTryOn'],photo
        note('member_original_person_photo_available_for_search' if args.search_only else 'member_original_person_photo_ready')
        _,reply=request(c,'/messages/from-current-photo',{'photoId':photo['photoId']});reply=own_candidates(c,reply)
        note('retained_own_upper_garment_has_real_companions',{'count':len(attachments(reply))})
        rid,reply=send(c,text_value=args.search_text)
        rows=catalog_rows(reply);assert rows,text(reply)
        if args.search_only:
            assert all(row['color_primary']!='BLACK' for image,row in rows),rows
            assert all(row['sub_category_code'] not in ['SKIRT','SHORTS','DENIM_SHORTS'] for image,row in rows),rows
            audit=m.audit(c,rid)
            policies=[e['details']['colorConditions'] for e in audit if e['kind']=='RETRIEVAL_INPUT']
            assert policies,'No executed retrieval input'
            for policy in policies:
                exclusions=[v for v in policy if v['operation']=='EXCLUDE' and v['value']=='BLACK']
                assert exclusions and all(v['coverage']=='PRIMARY' for v in exclusions),exclusions
            note('non_black_primary_pants_returned_without_scope_expansion',{'candidates':[row for image,row in rows],'policies':policies,'request':rid})
            report['passed']=True;save();raise SystemExit(0)
        jeans=[(image,row) for image,row in rows if row['sub_category_code']=='JEANS' and row['color_primary'] in ['DARK_GRAY','NAVY','BLACK','DARK_BLUE','INDIGO']]
        assert jeans,'No verified dark jeans in returned candidates'
        image,row=next(((image,row) for image,row in jeans if row['color_primary']=='DARK_GRAY'),jeans[0])
        note('dark_jeans_condition_has_a_verified_selectable_candidate',row)
        selected_id,_=request(c,'/actions/select',{'action':image['selectionAction']})
        end=time.monotonic()+240;board_id=None
        while time.monotonic()<end:
            state=c.call('/actions/board-state')
            if state.get('state')=='COMPLETE':
                board=c.wait(state)
                if attachments(board):board_id=state['requestId'];step(board_id,board);break
            time.sleep(1)
        assert board_id,'Mixed outfit board did not complete';note('real_mixed_outfit_board_ready')
        cursor=max([e['id'] for e in c.call('/events')]+[0])
        preview=c.call('/actions/prepare',{'actionId':'TRY_ON','sourceRequestId':board_id});assert not preview['confirmationRequired']
        fitting_id,submitted=request(c,'/actions/workflow',{'actionId':'TRY_ON','sourceRequestId':board_id,'contextToken':preview['contextToken'],'confirmHistorical':False})
        report['fittingRequest']=fitting_id;save()
        with m.fixtures.database_module.database() as db,db.cursor() as cur:
            cur.execute('SELECT r.task_id,r.status FROM agent_plan_receipts r JOIN agent_plans p ON p.plan_id=r.plan_id WHERE p.journey_id=%s AND r.request_id=%s',(c.journey,fitting_id));receipt=cur.fetchone();assert receipt, text(submitted)
            cur.execute('SELECT policy_json FROM fashion_color_policy_state WHERE journey_id=%s',(c.journey,));policies=[json.loads(r['policy_json']) for r in cur.fetchall()]
            assert any(v.get('value')=='DARK' and v.get('requirement')=='PREFERRED' for policy in policies for v in policy),policies
        note('active_color_policy_and_actual_tryon_task_created',{'taskId':receipt['task_id'],'status':receipt['status'],'policies':policies})
        audit=m.audit(c,fitting_id);report['taskAudit']=[e for e in audit if e['kind'] in ['ASYNC_TOOL_OUTCOME','TOOL_OUTPUT','RESPONSE_COMMITTED']];save()
        assert any(e['kind']=='ASYNC_TOOL_OUTCOME' and e['details'].get('state') in ['WAITING_ASYNC_TASK','TASK_COMPLETED'] for e in audit),audit
        note('async_state_is_backed_by_a_real_receipt')
        end=time.monotonic()+600;winner=None
        while time.monotonic()<end:
            for event in c.call('/events?after='+str(cursor)):
                if event.get('sourceRequestId')!=fitting_id:continue
                if event['kind']=='IMAGE':winner=event;break
                assert '图片任务未完成' not in event['text'],event['text']
            if winner:break
            time.sleep(2)
        assert winner,'Mixed fitting image not delivered within the bounded acceptance window'
        data=c.call(winner['imageUrl'].replace('/api/storefront',''),raw=True);assert len(data)>10000
        (OUT/'mixed-tryon-result.png').write_bytes(data)
        note('whole_outfit_image_delivered_to_original_request',{'taskId':winner['taskId'],'eventId':winner['id'],'requestId':winner['sourceRequestId'],'bytes':len(data)})
        report['passed']=True
    except Exception as error:
        report.update(passed=False,error=type(error).__name__+': '+str(error)[:1800]);save();raise
    finally:
        try:c.close()
        finally:save()
