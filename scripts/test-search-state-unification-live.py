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
parser.add_argument('--out',type=pathlib.Path,default=ROOT/'target/search-state-unification-20261027/live')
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
        assert c.call('/person-photo')['available']
        _,reply=request(c,'/messages/from-current-photo',{'photoId':c.call('/person-photo')['photoId']})
        reply=own_candidates(c,reply);rows=catalog_rows(reply)
        pants=[(image,row) for image,row in rows if row['category_code']=='BOTTOM' and row['sub_category_code'] not in ['SKIRT','SHORTS','DENIM_SHORTS']]
        assert pants,'No selectable pants in public-photo companion results'
        image,row=pants[0];report['selectedPants']=dict(row,candidateId=image['selectionAction']['candidateId']);save()
        request(c,'/actions/select',{'action':image['selectionAction']})
        end=time.monotonic()+240;board_id=None
        while time.monotonic()<end:
            state=c.call('/actions/board-state')
            if state.get('state')=='COMPLETE':
                board=c.wait(state)
                if attachments(board):board_id=state['requestId'];step(board_id,board);break
            time.sleep(1)
        assert board_id,'Mixed photo/catalog board did not complete'
        note('owned_photo_and_selected_catalog_pants_ready')
        rid,reply=send(c,text_value='保留刚选的这条裤子，帮我找上衣。')
        events=m.audit(c,rid);(OUT/'top-search-audit.json').write_text(json.dumps(events,ensure_ascii=False,indent=2,default=str),encoding='utf-8')
        results=catalog_rows(reply);assert results,text(reply)
        assert all(row['category_code']=='TOP' for image,row in results),results
        assert not any('这条裤子想搭哪件上衣' in text(reply) for _ in [0]),text(reply)
        compiled=[e['details'] for e in events if e['kind']=='SEARCH_STATE_COMPILED'];assert compiled,events
        assert all(v['target']=='TOP' and v['anchor']==report['selectedPants']['candidateId'] for v in compiled),compiled
        note('selected_pants_are_retained_while_real_top_candidates_are_returned',{'request':rid,'results':[row for image,row in results],'states':compiled})
        assert any(v['reviewMode']=='CODE_ONLY_CONFIRMED_COMPANION' for v in compiled),'Clear selected-garment request did not take its confirmed fast path'
        note('simple_request_review_policy',{'modes':list({v['reviewMode'] for v in compiled}),'modelRoles':[e['details'].get('role') for e in events if e['kind']=='MODEL_INPUT']})
        # A more specific requirement must still use semantic review and retain the correct object.
        rid,reply=send(c,text_value='还是保留刚选的这条裤子，帮我找上衣，最好宽松一点。')
        events=m.audit(c,rid);(OUT/'complex-search-audit.json').write_text(json.dumps(events,ensure_ascii=False,indent=2,default=str),encoding='utf-8')
        compiled=[e['details'] for e in events if e['kind']=='SEARCH_STATE_COMPILED'];assert compiled and any(v['reviewMode']=='SEMANTIC_REVIEW' for v in compiled),text(reply)
        assert all(v['target']=='TOP' and v['anchor']==report['selectedPants']['candidateId'] for v in compiled),compiled
        results=catalog_rows(reply)
        assert results and all(row['category_code']=='TOP' for image,row in results),text(reply)
        note('complex_request_keeps_review_without_reverting_target',{'request':rid,'count':len(results),'states':compiled})
        report['passed']=True;save()
    except Exception as error:
        report.update(passed=False,error=type(error).__name__+': '+str(error)[:1800]);save();raise
    finally:
        try:c.close()
        finally:save()
