"""Opt-in local acceptance with an isolated member and a public photo fixture.

Exercises real fitting while another garment is selected, then reuses the original
person photo to retrieve companion garments. Never replays customer tasks/photos.
"""
import importlib.util,json,pathlib,time,uuid

ROOT=pathlib.Path(__file__).resolve().parents[1]
s=importlib.util.spec_from_file_location('photo_matrix',ROOT/'scripts/test-search-contract-live-matrix.py')
m=importlib.util.module_from_spec(s);s.loader.exec_module(m)
OUT=ROOT/'target/photo-workflow-fix-20261026/live';OUT.mkdir(parents=True,exist_ok=True)
report={'checks':{},'requests':[],'fixture':'public catalog person','usesCustomerSession':False}

def save():
    (OUT/'report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8')
def note(name,data=True):
    report['checks'][name]=data;save();print(name+'=PASS',flush=True)
def request(c,path,body):
    rid=str(uuid.uuid4());value=c.wait(c.call(path,body,request_id=rid))
    report['requests'].append({'id':rid,'path':path,'text':m.text(value)[:1600]});save()
    return rid,value

with m.fixtures.test_device() as token:
    c=m.h.Client(token)
    try:
        c.start(member=True);report['journey']=c.journey
        tops=c.message('TOPS');choices=m.h.attachments(tops);assert len(choices)>=2,m.text(tops)
        request(c,'/actions/select',{'action':choices[0]['selectionAction']})
        waiting=c.workflow('TRY_ON_SINGLE');assert '全身照' in m.text(waiting),m.text(waiting)
        consent=c.call('/journeys/'+c.journey+'/photo-consent')
        c.call('/journeys/'+c.journey+'/photo-consent',{'consentVersion':consent['consentVersion'],'granted':True})
        cursor=max([e['id'] for e in c.call('/events')]+[0])
        rid,submitted,_=m.send(c,image=ROOT/'target/kiosk-public-person.jpg',purpose='TRY_ON')
        report['requests'].append({'id':rid,'path':'/messages TRY_ON','text':m.text(submitted)[:1600]});save()
        # Wording is presentation, not task authority; the durable receipt below proves submission.
        person=c.call('/person-photo');assert person['available'] and person['readyForTryOn'],person
        photo=c.call(person['imageUrl'].replace('/api/storefront',''),raw=True);assert len(photo)>10000
        note('member_original_photo_readable',{'bytes':len(photo)})
        # This must happen before the supplier finishes, without cancelling the original task.
        with m.fixtures.database_module.database() as db,db.cursor() as cur:
            cur.execute('SELECT r.task_id,r.status FROM agent_plan_receipts r JOIN agent_plans p ON p.plan_id=r.plan_id WHERE p.journey_id=%s AND r.request_id=%s',(c.journey,rid))
            receipt=cur.fetchone()
            assert receipt and receipt['status'] in ['RUNNING','UNKNOWN'],receipt
            report['originalTaskBeforeNewSelection']=receipt;save()
        selected_request,selected=request(c,'/actions/select',{'action':choices[1]['selectionAction']})
        note('new_selection_accepted_while_original_fitting_in_flight',{'requestId':selected_request})
        end=time.monotonic()+600;winner=None
        while time.monotonic()<end:
            for event in c.call('/events?after='+str(cursor)):
                if event.get('sourceRequestId')!=rid:continue
                if event['kind']=='IMAGE':winner=event;break
                assert '图片任务未完成' not in event['text'],event['text']
            if winner:break
            time.sleep(2)
        assert winner,'Original fitting did not deliver within the bounded acceptance window'
        data=c.call(winner['imageUrl'].replace('/api/storefront',''),raw=True);assert len(data)>10000
        note('old_fitting_result_delivered_to_original_request',{'requestId':winner['sourceRequestId'],'eventId':winner['id'],'taskId':winner['taskId'],'bytes':len(data)})
        assert winner.get('actions',[])==[],'Historical task must not offer actions against the newly selected garment'
        # Reuse is deliberately the endpoint which previously inherited stale TRY_ON metadata.
        reuse_id,reply=request(c,'/messages/from-current-photo',{'photoId':person['photoId']})
        note('member_original_photo_reused_for_own_clothes',{'requestId':reuse_id})
        for attempt in range(12):
            if m.h.attachments(reply):break
            choices=[a for a in m.actions(reply) if a['id'].startswith('OWN_MATCH|')]
            if choices:
                choice=next((a for a in choices if '推荐下' in a['label'] or '保留上装' in a['label']),None)
                assert choice,'No upper-garment direction found for the public fixture'
                reply=c.workflow(choice['id']);continue
            views=c.call('/photo-recognition/current')
            pending=next((v for v in views if v['status']=='NEEDS_CONFIRMATION'),None)
            if pending:
                top=next(g for g in pending['result']['garments'] if g['category']=='TOP')
                fields=top.get('evidence',{}).get('confirmationFields',[])
                assert fields and set(fields)<={'COLOR','CATEGORY'},fields
                confirmed=c.call('/photo-recognition/confirm',{'id':pending['id'],'revision':pending['revision'],'requestId':str(uuid.uuid4()),'garmentId':top['anchorId'],'mode':'CONFIRM_FIELDS','color':'BLACK' if 'COLOR' in fields else None,'category':'TOP' if 'CATEGORY' in fields else None,'fit':None,'pattern':None,'polygon':[]})
                reply=c.wait(c.call('/photo-recognition/continue',{'id':confirmed['id'],'revision':str(confirmed['revision'])}));continue
            direction=next((v for v in views if v['status']=='NEEDS_DIRECTION'),None)
            if direction:
                reply=c.wait(c.call('/photo-recognition/retry',{'id':direction['id'],'revision':str(direction['revision']),'sourceCategory':'TOP'}));continue
            time.sleep(2)
            timeline=c.call('/timeline');reply=next((r for r in reversed(timeline) if r['role']=='assistant'),reply)
        images=m.h.attachments(reply);assert images,m.text(reply)
        assert all(a.get('selectionAction',{}).get('type') in ['TEMPORARY_EXTERNAL_CANDIDATE','EXTERNAL_COMPANION'] for a in images)
        note('own_upper_garment_returns_real_companion_candidates',{'count':len(images),'text':m.text(reply)[:1200]})
        report['passed']=True
    except Exception as error:
        report.update(passed=False,error=type(error).__name__+': '+str(error)[:1800]);save();raise
    finally:
        try:c.close()
        finally:save()
