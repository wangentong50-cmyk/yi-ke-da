"""Read-only full public-garment manifest check; no credentials or private payload output."""
import argparse
import importlib.util
import json
import pathlib
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parents[1]
p = argparse.ArgumentParser(); p.add_argument('--collection', required=True); args = p.parse_args()
spec = importlib.util.spec_from_file_location('manifest_config', ROOT/'scripts/fashion-evaluation-workbench.py')
config = importlib.util.module_from_spec(spec); spec.loader.exec_module(config)
c = config.configuration(); headers = {'Content-Type':'application/json'}
if c.get('app.fashion.semantic.qdrant-api-key'): headers['api-key'] = c['app.fashion.semantic.qdrant-api-key']
base = 'http://'+c.get('app.fashion.semantic.qdrant-host','127.0.0.1')+':6333/collections/'+args.collection

def call(path, body):
    request = urllib.request.Request(base+path, json.dumps(body).encode(), headers)
    with urllib.request.urlopen(request, timeout=20) as response: return json.load(response)['result']

fil = {'must':[{'key':'scope','match':{'value':'PUBLIC_REFERENCE'}},{'key':'entityType','match':{'value':'REFERENCE_GARMENT'}}]}
count = call('/points/count', {'filter':fil,'exact':True})['count']
all_points = []; offset = None
while True:
    body = {'filter':fil,'limit':250,'with_payload':True,'with_vector':False}
    if offset: body['offset'] = offset
    result = call('/points/scroll', body)
    all_points.extend(result['points']); offset = result.get('next_page_offset')
    if offset is None: break
expected = {'embeddingModel':c.get('app.fashion.semantic.embedding-model','text-embedding-v4'),
    'embeddingDimensions':int(c.get('app.fashion.semantic.embedding-dimensions','1024')),
    'taxonomyVersion':'fashion-taxonomy-20261001-v1'}
invalid = []
for point in all_points:
    meta = point['payload']
    if not meta.get('sourceContentHash') or any(str(meta.get(k)) != str(v) for k,v in expected.items()): invalid.append(point['id'])
report = {'collection':args.collection,'publicGarments':count,'checkedAll':len(all_points),'invalidManifestCount':len(invalid),'expected':expected,'pass':count > 0 and count == len(all_points) and not invalid}
(ROOT/'target/vector-repair-manifest.json').write_text(json.dumps(report,indent=2),encoding='utf-8')
print(json.dumps(report)); assert report['pass'], 'Incomplete or mismatched manifest'
