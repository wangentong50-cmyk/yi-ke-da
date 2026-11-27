"""Real semantic requests and locked catalog collages; no paid image generation or customer writes."""
import datetime, importlib.util, json, pathlib, sys, uuid

ROOT=pathlib.Path(__file__).resolve().parents[1]
sys.stdout.reconfigure(encoding='utf-8')
def module(name,file):
    spec=importlib.util.spec_from_file_location(name,ROOT/'scripts'/file)
    obj=importlib.util.module_from_spec(spec);spec.loader.exec_module(obj);return obj
h=module('trousers_http','test-storefront-feedback.py')
fixtures=module('trousers_devices','showcase-test-fixtures.py')
dbmodule=fixtures.database_module

def run():
    report={'source':'REAL_HTTP_CURRENT_LOCAL_SERVICE','status':'RUNNING','observedAt':datetime.datetime.now(datetime.timezone.utc).isoformat(),
            'runtime':json.loads((ROOT/'target/runtime/preview-8092.metadata.json').read_text(encoding='utf-8-sig')),'checks':[]}
    path=ROOT/'target/trousers-experience-live-20261006.json'
    def save():path.write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8')
    def note(name,**facts):report['checks'].append({'name':name,'passed':True,'facts':facts});save();print(name+'=PASS',flush=True)
    with fixtures.test_device() as token:
        client=h.Client(token)
        def text(message):
            boundary='TrouserProbe'+uuid.uuid4().hex
            body=(f'--{boundary}\r\nContent-Disposition: form-data; name="text"\r\n\r\n{message}\r\n--{boundary}--\r\n').encode()
            return client.wait(client.call('/messages',body,content_type='multipart/form-data; boundary='+boundary))
        def facts(reply):
            with dbmodule.database() as db,db.cursor() as cur:
                cur.execute('SELECT state_json FROM fashion_visual_guide_state WHERE journey_id=%s',(client.journey,))
                state=json.loads(cur.fetchone()['state_json']); categories=[]
                for code in h.codes(reply):
                    index=int(code.rsplit('-',1)[-1]);look=code.removeprefix('DATASET-').rsplit('-',1)[0]
                    cur.execute('SELECT g.sub_category_code FROM fashion_reference_garments g JOIN fashion_reference_looks l ON l.id=g.reference_look_id WHERE l.reference_code=%s AND g.item_index=%s',(look,index))
                    row=cur.fetchone()
                    # Candidate codes may use the full source filename as the look reference.
                    assert row,code
                    categories.append(row['sub_category_code'])
                return state,categories
        try:
            client.start();report['journeyId']=client.journey;save()
            shirts=text('给我找几件衬衫');assert h.attachments(shirts),shirts
            shirt=h.codes(shirts)[0]
            client.wait(client.call('/actions/select',{'action':h.attachments(shirts)[0]['selectionAction']}))
            casual=text('保留这件衬衫，给我找休闲裤搭配')
            state,_=facts(casual);assert state['query']['category']=='CASUAL_PANTS',state['query']
            note('baseline_casual_query_is_explicit')
            strict=text('你把西裤的给我找出来吧我去搭配这个衬衫')
            state,categories=facts(strict);assert state['query']['category']=='TROUSERS',state['query']
            assert state['anchorCode']==shirt and categories and set(categories)=={'TROUSERS'},categories
            note('exact_user_phrase_overrides_old_casual_category',category=state['query']['category'],count=len(categories))
            chosen=h.attachments(strict)[min(2,len(categories)-1)]
            board=client.wait(client.call('/actions/select',{'action':chosen['selectionAction']}))
            assert any(a['selectionRank']==0 for a in h.attachments(board)),board
            actions=h.actions(board);assert actions[0]['id']=='TRY_ON_PHOTO' and actions[0]['label']=='拍照试穿这套',actions
            insights=client.call('/journey-insights')
            selected={g['candidateCode'] for g in insights['state']['selectedItems']}
            assert shirt in selected and chosen['selectionAction']['candidateId'] in selected,selected
            note('locked_pair_auto_collage_and_whole_outfit_first',actions=[a['id'] for a in actions])
            narrow=text('我想找宽松的西裤，不要休闲裤，继续搭配这件衬衫')
            state,categories=facts(narrow);assert state['query']['category']=='TROUSERS'
            assert all(c=='TROUSERS' for c in categories),categories
            note('loose_suit_trousers_remain_suit_trousers',count=len(categories),hasClarification=bool(h.actions(narrow)))
            # Exhaust the subtype under an impossible visible palette. Alternative actions may exist,
            # but no candidate of another subtype may be displayed without explicit approval.
            absent=text('只找亮紫色的西裤给这个衬衫搭配，不要其他颜色，也不要其他裤子')
            state,categories=facts(absent);assert state['query']['category']=='TROUSERS'
            assert all(c=='TROUSERS' for c in categories),categories
            if not categories:assert h.actions(absent),absent
            note('insufficient_exact_query_asks_before_relaxing',count=len(categories))
            report['status']='PASS';save()
        except Exception as error:
            report['status']='FAIL';report['error']=str(error)[:1800];save();raise
        finally:client.close()

if __name__=='__main__':run()
