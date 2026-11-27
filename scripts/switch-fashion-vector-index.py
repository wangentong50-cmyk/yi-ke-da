"""Switch only the local collection property after recorded live validation gates."""
import argparse
import datetime
import importlib.util
import json
import pathlib
import re

ROOT = pathlib.Path(__file__).resolve().parents[1]
p = argparse.ArgumentParser(); p.add_argument('--collection', required=True); args = p.parse_args()
manifest = json.loads((ROOT/'target/vector-repair-manifest.json').read_text(encoding='utf-8'))
comparison = json.loads((ROOT/'target/vector-repair-comparison.json').read_text(encoding='utf-8'))
assert manifest['pass'] and manifest['collection'] == args.collection
assert comparison['shadowCollection'] == args.collection and comparison['semanticUnavailable'] == 0
assert all(r['shadowTop5'] and r['shadowVectorDiagnostics']['provenanceRejected'] == 0 for r in comparison['rows'])
spec = importlib.util.spec_from_file_location('switch_config', ROOT/'scripts/fashion-evaluation-workbench.py')
config = importlib.util.module_from_spec(spec); spec.loader.exec_module(config)
c = config.configuration()
assert c['app.fashion.semantic.strict-reference-version'].lower() == 'true'
old = c['app.fashion.semantic.collection-name']
path = ROOT/'application-local.properties'; original = path.read_text(encoding='utf-8-sig')
changed, count = re.subn(r'^app\.fashion\.semantic\.collection-name=.*$', 'app.fashion.semantic.collection-name='+args.collection, original, flags=re.M)
assert count == 1, 'Expected a single external local collection setting'
# Rollback requires only the collection name, not a copy of credential-bearing configuration.
backup = {'previousCollection':old,'newCollection':args.collection,'strictReferenceVersion':True,
    'switchedAt':datetime.datetime.now(datetime.timezone(datetime.timedelta(hours=8))).isoformat()}
(ROOT/'target/vector-repair-switch.json').write_text(json.dumps(backup,indent=2),encoding='utf-8')
path.write_text(changed,encoding='utf-8')
print(json.dumps(backup))
