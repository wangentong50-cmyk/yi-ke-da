"""Real semantic OR, soft aesthetic and same-query next-batch checks on an isolated guest."""
import datetime, importlib.util, json, pathlib, sys, uuid

ROOT=pathlib.Path(__file__).resolve().parents[1]
sys.stdout.reconfigure(encoding='utf-8')
def module(name,file):
    spec=importlib.util.spec_from_file_location(name,ROOT/'scripts'/file)
    obj=importlib.util.module_from_spec(spec);spec.loader.exec_module(obj);return obj
h=module('polo_http','test-storefront-feedback.py')
fixtures=module('polo_devices','showcase-test-fixtures.py')

def run():
    report={'source':'REAL_HTTP_CURRENT_LOCAL_SERVICE','status':'RUNNING','observedAt':datetime.datetime.now(datetime.timezone.utc).isoformat(),
            'runtime':json.loads((ROOT/'target/runtime/preview-8092.metadata.json').read_text(encoding='utf-8-sig')),'checks':[]}
    path=ROOT/'target/polo-alternatives-live-20261006.json'
    def save():path.write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8')
    def note(name,**facts):report['checks'].append({'name':name,'passed':True,'facts':facts});save();print(name+'=PASS',flush=True)
    with fixtures.test_device() as token:
        client=h.Client(token)
        def text(message):
            boundary='PoloProbe'+uuid.uuid4().hex
            body=(f'--{boundary}\r\nContent-Disposition: form-data; name="text"\r\n\r\n{message}\r\n--{boundary}--\r\n').encode()
            return client.wait(client.call('/messages',body,content_type='multipart/form-data; boundary='+boundary))
        def facts(reply):
            with fixtures.database_module.database() as db,db.cursor() as cur:
                cur.execute('SELECT state_json FROM fashion_visual_guide_state WHERE journey_id=%s',(client.journey,))
                state=json.loads(cur.fetchone()['state_json']);items=[]
                for code in h.codes(reply):
                    index=int(code.rsplit('-',1)[-1]);look=code.removeprefix('DATASET-').rsplit('-',1)[0]
                    cur.execute('SELECT g.sub_category_code,g.color_primary FROM fashion_reference_garments g JOIN fashion_reference_looks l ON l.id=g.reference_look_id WHERE l.reference_code=%s AND g.item_index=%s',(look,index))
                    row=cur.fetchone();assert row,code
                    if row['sub_category_code']=='POLO_SHIRT':row['sub_category_code']='POLO'
                    items.append(row)
                return state,items
        try:
            client.start();report['journeyId']=client.journey;save()
            # Recreate the scoped light-Polo dislike without touching the customer's membership.
            text('我不喜欢浅色的POLO衫，请帮我找其他颜色的POLO')
            with fixtures.database_module.database() as db,db.cursor() as cur:
                cur.execute("SELECT preferences_json FROM storefront_candidate_feedback WHERE journey_id=%s AND status='ACTIVE'",(client.journey,))
                wishes=[p for row in cur.fetchall() for p in json.loads(row['preferences_json'])]
                assert any(p['scopeCode']=='POLO' and p['dimensionCode']=='COLOR_TONE' and p['valueCode']=='LIGHT' and p['polarity']=='NEGATIVE' for p in wishes),wishes
            note('light_polo_negative_record_is_real_and_journey_scoped')
            reply=text('帮我推荐一个上一杯看起来比较干净清爽的，最好是POLO衫或者衬衫')
            state,items=facts(reply);q=state['query']
            assert set(q['categories'])=={'POLO','SHIRT'},q
            assert q['style']=='' and q['preferred'],q
            assert not q['excluded'],'Historical Polo dislikes must stay scoped memory, not become a shirt constraint: '+str(q)
            assert len(items)==6 and {i['sub_category_code'] for i in items}=={'POLO','SHIRT'},items
            note('original_phrase_preserves_both_categories_and_soft_wishes',count=len(items),query=q)
            light={'WHITE','OFF_WHITE','CREAM','IVORY','LIGHT_GRAY','LIGHT_GREY','LIGHT_BLUE','LIGHT_PINK'}
            assert all(i['sub_category_code']!='POLO' or i['color_primary'] not in light for i in items),items
            note('scoped_light_polo_dislike_survives_or_query')
            with fixtures.database_module.database() as db,db.cursor() as cur:
                cur.execute("SELECT preferences_json FROM storefront_candidate_feedback WHERE journey_id=%s AND status='ACTIVE'",(client.journey,))
                declarations=[p for row in cur.fetchall() for p in json.loads(row['preferences_json'])]
                assert all(p['scopeCode']=='POLO' for p in declarations),declarations
            note('historical_negative_is_not_redeclared_for_shirts')
            old=set(h.codes(reply));next_reply=client.wait(client.call('/actions/workflow',{'actionId':'MORE_OPTIONS'}))
            new_state,new_items=facts(next_reply)
            assert new_state['query']==q,(new_state['query'],q)
            assert len(new_items)==6 and all(i['sub_category_code'] in {'POLO','SHIRT'} for i in new_items),new_items
            assert not old.intersection(h.codes(next_reply)),(old,h.codes(next_reply))
            note('next_batch_keeps_query_and_excludes_already_shown',count=len(new_items))
            previous_ids=old|set(h.codes(next_reply))
            natural=text('这些不太合适，再推荐一批同样类型的，条件不变')
            natural_state,natural_items=facts(natural)
            assert natural_state['query']==q and natural_items,(natural_state['query'],natural_items)
            assert not previous_ids.intersection(h.codes(natural)),h.codes(natural)
            note('natural_next_batch_shares_the_validated_workflow',count=len(natural_items))
            strict=text('只找衬衫，不要POLO，也不要其他上衣')
            strict_state,strict_items=facts(strict)
            assert strict_state['query']['category']=='SHIRT' and not strict_state['query']['categories'],strict_state['query']
            assert strict_items and all(i['sub_category_code']=='SHIRT' for i in strict_items),strict_items
            note('explicit_new_single_category_replaces_old_or_query',count=len(strict_items))
            report['status']='PASS';save()
        except Exception as error:
            report['status']='FAIL';report['error']=str(error)[:1800];save();raise
        finally:client.close()

if __name__=='__main__':run()
