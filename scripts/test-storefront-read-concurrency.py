"""Bounded local read-endpoint concurrency on one disposable journey, no model calls.

This is not a 30-customer, recommendation-generation, or production capacity test.
"""
import concurrent.futures
import importlib.util
import json
import pathlib
import time
import urllib.request

root=pathlib.Path(__file__).resolve().parents[1]
spec=importlib.util.spec_from_file_location('feedback',root/'scripts/test-storefront-feedback.py')
helper=importlib.util.module_from_spec(spec);spec.loader.exec_module(helper)
client=helper.Client();results=[]
try:
    client.start(True)
    cookie='; '.join(c.name+'='+c.value for c in client.jar)
    endpoints=['/preferences','/recommendation-context','/outfit-history']
    def read(index):
        started=time.monotonic()
        request=urllib.request.Request(helper.BASE+endpoints[index%len(endpoints)],
            headers={'Cookie':cookie,'X-Storefront-CSRF':client.csrf})
        with urllib.request.urlopen(request,timeout=30) as response:
            assert response.status==200
            json.loads(response.read())
        return round((time.monotonic()-started)*1000,3)
    for concurrency in (1,10,30):
        count=concurrency*3;started=time.monotonic()
        with concurrent.futures.ThreadPoolExecutor(max_workers=concurrency) as pool:
            latencies=sorted(pool.map(read,range(count)))
        results.append(dict(concurrency=concurrency,requests=count,errors=0,
            p50Milliseconds=latencies[(len(latencies)-1)//2],
            p95Milliseconds=latencies[min(len(latencies)-1,int(len(latencies)*.95))],
            elapsedSeconds=round(time.monotonic()-started,3)))
    report=dict(source='local-read-only-one-disposable-journey',results=results,
                note='Small warm endpoint sample; no expensive models, writes, vector load, or sustained multi-customer traffic.')
    (root/'target/storefront-read-concurrency-report.json').write_text(json.dumps(report,indent=2),encoding='utf-8')
    print(json.dumps(report))
finally:client.close()
