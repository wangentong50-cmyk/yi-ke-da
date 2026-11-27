"""Publish only synthetic scenario data and sanitized test counts; never copy Surefire properties."""
import collections, json, math, pathlib, re, statistics, xml.etree.ElementTree as ET
ROOT=pathlib.Path(__file__).resolve().parents[1]
DEST=ROOT/'docs/features/evidence/scenarios-20261015'

def dump(name,data):
    DEST.mkdir(parents=True,exist_ok=True)
    (DEST/name).write_text(json.dumps(data,ensure_ascii=False,indent=2),encoding='utf8')

if __name__=='__main__':
    live=json.loads((ROOT/'target/storefront-scenarios-live.json').read_text(encoding='utf8'))
    assert live['total']==45 and live['passed']==45
    elapsed=sorted(c['elapsedMs'] for c in live['cases'])
    calls=[t for c in live['cases'] for t in c['trace'] if t['stage']=='MODEL']
    summary={'model':live['model'],'humanGold':False,'source':'ENGINEERED_WORKFLOW_CONTRACT','planningReasoningEffort':'none (matches existing showcase launcher)',
        'scenarioCount':live['total'],'passed':live['passed'],'logicalModelCalls':len(calls),
        'families':dict(collections.Counter(c['kind'] for c in live['cases'])),
        'scenarioLatencyMs':{'median':round(statistics.median(elapsed)),'p95':elapsed[math.ceil(len(elapsed)*.95)-1],'max':max(elapsed)},
        'scope':'Real text model plus real guide and button execution, isolated state and mocked retrieval/media; not live end-to-end latency or human-rated accuracy.',
        'customerStateWrites':0,'privatePhotoUploads':0,'liveImageRequests':0,
        'cases':[{'id':c['id'],'family':c['kind'],'message':c['input'],'answer':c['answer'],'passed':c['passed'],'elapsedMs':c['elapsedMs'],
            'modelActions':[t['proposal'].get('action','INDEPENDENT_VERIFICATION') for t in c['trace'] if t['stage']=='MODEL'],
            'replies':[{'text':t['text'],'buttons':t['buttons']} for t in c['trace'] if t['stage']=='RESULT']} for c in live['cases']]}
    dump('real-text-scenarios.json',summary)
    log=(ROOT/'target/scenario-full-final.log').read_text(encoding='utf8',errors='replace')
    assert 'BUILD SUCCESS' in log
    totals={key:0 for key in ['tests','failures','errors','skipped']};classes=[]
    for path in (ROOT/'target/surefire-reports').glob('TEST-*.xml'):
        suite=ET.parse(path).getroot();row={key:int(suite.get(key,0)) for key in totals}
        classes.append({'name':suite.get('name'),**row})
        for key in totals:totals[key]+=row[key]
    assert not totals['failures'] and not totals['errors']
    matches=re.findall(r'Tests run: (\d+), Failures: (\d+), Errors: (\d+), Skipped: (\d+)',log)
    assert matches and tuple(map(int,matches[-1]))==tuple(totals[k] for k in ['tests','failures','errors','skipped'])
    totals['passed']=totals['tests']-totals['skipped'];totals['classes']=len(classes)
    node=0
    for name in ['scenario-node.log','scenario-live-actions.log']:
        data=(ROOT/'target'/name).read_text(encoding='utf8',errors='replace')
        assert re.search(r'fail 0\b',data);node+=int(re.search(r'pass (\d+)',data)[1])
    isolation=json.loads((ROOT/'target/scenario-database-isolation.json').read_text(encoding='utf8'))
    assert isolation['schemaRemoved'] and isolation['exitCode']==0
    dump('tests.json',{'command':'python scripts/run-scenario-regression.py (mvn verify, PERSISTENCE_INTEGRATION=true)',
        'counts':totals,'nodePassed':node,'mysqlIsolation':isolation,'classes':classes})
    for source,destination in [('storefront-shopping-scenarios.json','real-http-shopping.json'),('storefront-entry-contract-report.json','session-contract.json')]:
        path=ROOT/'target'/source
        if path.exists():dump(destination,json.loads(path.read_text(encoding='utf8')))
    print(json.dumps({'java':totals,'node':node,'liveText':summary['scenarioCount'],'logicalModelCalls':len(calls),'scenarioLatencyMs':summary['scenarioLatencyMs']},ensure_ascii=False))
