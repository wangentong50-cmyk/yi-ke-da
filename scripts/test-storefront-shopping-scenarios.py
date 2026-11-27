"""Actual local HTTP catalog browsing in a disposable terminal/journey. No selection or image jobs."""
import importlib.util, json, pathlib, time
ROOT=pathlib.Path(__file__).resolve().parents[1]

def module(name,file):
    spec=importlib.util.spec_from_file_location(name,ROOT/'scripts'/file)
    m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m);return m

def run():
    http=module('shopping_http','test-storefront-feedback.py')
    fixtures=module('shopping_fixtures','showcase-test-fixtures.py')
    checks=[]
    with fixtures.test_device() as token:
        client=http.Client(token)
        try:
            client.start()
            for scenario in ['TOPS','BOTTOMS','TOPS','BOTTOMS']:
                started=time.monotonic();first=client.message(scenario);initial=http.codes(first)
                assert initial and len(initial)==len(set(initial))
                details=client.call('/candidate-details')
                wanted='TOP' if scenario=='TOPS' else 'BOTTOM'
                conditions=client.call('/current-conditions')
                assert next(f['value'] for f in conditions['fields'] if f['dimension']=='CATEGORY')==wanted
                assert details and all(d['action']['candidateId'] in initial for d in details)
                assert all(d['attributes'] for d in details)
                first_image=http.attachments(first)[0]['dataUrl']
                assert client.call(first_image.removeprefix('/api/storefront'),raw=True)
                more=client.workflow('MORE_OPTIONS');additional=http.codes(more)
                assert additional and set(additional).isdisjoint(initial)
                ids=initial+additional
                with fixtures.database_module.database() as database,database.cursor() as cursor:
                    cursor.execute('SET SESSION TRANSACTION READ ONLY')
                    cursor.execute("SELECT g.category_code FROM fashion_reference_garments g JOIN fashion_reference_looks l ON l.id=g.reference_look_id WHERE CONCAT('DATASET-',l.reference_code,'-',g.item_index) IN ("+','.join(['%s']*len(ids))+")",ids)
                    facts=cursor.fetchall()
                    assert len(facts)==len(ids) and all(row['category_code']==wanted for row in facts)
                previous=client.workflow('PREVIOUS_BATCH');assert http.codes(previous)==initial
                following=client.workflow('NEXT_BATCH');assert http.codes(following)==additional
                checks.append({'entry':scenario,'expectedSlot':wanted,'initialCount':len(initial),
                    'nextCount':len(additional),'actualCatalogRoleVerified':True,'imageRead':True,'exactPreviousNext':True,
                    'elapsedMs':round((time.monotonic()-started)*1000)})
            # An independent visitor cannot read this journey's candidate image.
            foreign=http.Client(token)
            try:
                foreign.start()
                try:foreign.call(first_image.removeprefix('/api/storefront'),raw=True)
                except AssertionError as denied:assert any(s in str(denied) for s in ['HTTP 403','HTTP 404'])
                else:raise AssertionError('A foreign journey read a candidate asset')
            finally:foreign.close()
        finally:client.close()
    return {'passed':True,'imageGenerationCalls':0,'privatePhotoUploads':0,'checks':checks}

if __name__=='__main__':
    try:report=run()
    except BaseException as failure:
        (ROOT/'target/storefront-shopping-scenarios.json').write_text(json.dumps({'passed':False,'failure':str(failure)},ensure_ascii=False,indent=2),encoding='utf8')
        raise
    (ROOT/'target/storefront-shopping-scenarios.json').write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf8')
    print('SHOPPING_SCENARIOS=PASS')
