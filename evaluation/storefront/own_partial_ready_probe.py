"""Live partial-ready probe using a synthetic photo and a disposable terminal.

The user authorized completing remaining non-voice scenarios with synthetic
photos. This supplemental probe does not modify the earlier approval artifact.
"""
import importlib.util
import json
from datetime import datetime, timezone
from pathlib import Path

here=Path(__file__).resolve().parent
spec=importlib.util.spec_from_file_location('continuation',here/'continue_run.py')
run=importlib.util.module_from_spec(spec);spec.loader.exec_module(run)
ev=run.ev
out=ev.ROOT/'target/storefront-eval-20261101/partial-ready'/datetime.now().strftime('%Y%m%d-%H%M%S')
out.mkdir(parents=True)
catalog=ev.freeze_catalog();ev.dump(out/'catalog.json',catalog)
row=run.execute('OWN-05',out,ev.catalog_index(catalog),False)
report={'startedAt':datetime.now(timezone.utc).isoformat(),
        'runtime':json.loads((ev.ROOT/'target/runtime/preview-8092.metadata.json').read_text(encoding='utf-8-sig')),
        'authorization':'User authorized remaining non-voice cases and synthetic images in conversation.',
        'catalogUnchanged':ev.freeze_catalog()==catalog,'cases':[row]}
ev.dump(out/'results.json',ev.sanitize(report))
print('REPORT '+str(out),flush=True)
