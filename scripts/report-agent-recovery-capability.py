"""Summarize isolated recovery probes, preserving failures and distinguishing model/fixture scope."""
import argparse
import collections
import hashlib
import importlib.util
import json
from pathlib import Path
import urllib.request

ROOT = Path(__file__).resolve().parents[1]


def read(path):
    return json.loads(path.read_text(encoding='utf-8'))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--evidence', type=Path, default=ROOT / 'target/recovery-capability-20261026')
    parser.add_argument('--out', type=Path, default=ROOT / 'docs/evaluation/recovery-capability-20261026')
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    traces = args.out / 'traces'
    traces.mkdir(exist_ok=True)
    # Credentials are never part of the request journal, and are checked again before exporting it.
    spec = importlib.util.spec_from_file_location('recovery_settings', ROOT / 'scripts/fashion-evaluation-workbench.py')
    settings = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(settings)
    private_key = settings.configuration().get('spring.ai.openai.api-key', '')

    def write(path, value):
        text = json.dumps(value, ensure_ascii=False, indent=2)
        if private_key:
            text = text.replace(private_key, '[REDACTED]')
        path.write_text(text, encoding='utf-8')

    rows = []
    batches = [
        ('initial', 'first-live-run'), ('repeated', 'repeated-live'),
        ('canonical_intent', 'canonical-intent-live'), ('semantic_verifier', 'semantic-live'),
    ]
    for batch, directory in batches:
        folder = args.evidence / directory
        for item in read(folder / 'live-summary.json'):
            row = dict(item, batch=batch)
            repeat = row.get('repeat', 1)
            source = folder / f"live-{row['case']}-{repeat}.json"
            if not source.exists():
                source = folder / f"live-{row['case']}.json"
            name = f"{batch}-{row['case']}-{repeat}.json"
            write(traces / name, read(source))
            row['trace'] = 'traces/' + name
            rows.append(row)
    grouped = collections.defaultdict(list)
    for row in rows:
        grouped[row['case']].append(row)
    groups = {name: {'attempts': len(values), 'completed': sum(v['passed'] for v in values),
                     'failed': sum(not v['passed'] for v in values)} for name, values in grouped.items()}
    baseline = read(args.evidence / 'production-hashes.json')
    changed = [path for path, digest in baseline.items()
               if hashlib.sha256((ROOT / path).read_bytes()).hexdigest() != digest]
    before = read(args.evidence / 'runtime-before.json')
    after = read(ROOT / 'target/runtime/preview-8092.metadata.json')
    with urllib.request.urlopen('http://127.0.0.1:8092/actuator/health', timeout=4) as response:
        health = json.load(response)
    controlled = read(args.evidence / 'controlled-summary.json')
    summary = {
        'date': '2026-10-26',
        'scope': 'REAL_MODELS_AND_PRODUCTION_RECOVERY_CLASSES_WITH_ISOLATED_CATALOG_FIXTURES',
        'controlledPassed': sum(int(v['tests']) - int(v['skipped']) - int(v['errors']) - int(v['failures']) for v in controlled),
        'controlledSkipped': sum(int(v['skipped']) for v in controlled),
        'realModelAttempts': len(rows), 'completed': sum(v['passed'] for v in rows),
        'incomplete': sum(not v['passed'] for v in rows),
        'upstreamModelRequests': sum(v['upstreamCalls'] for v in rows),
        'groups': groups, 'productionFilesChecked': len(baseline), 'changedProductionFiles': changed,
        'runtimeUnchanged': before == after, 'runtime': after, 'health': health,
        'customerWrites': 0, 'paidImageTasks': 0, 'realInventoryRetrievalTested': False,
        'realPhotoReviewTested': False, 'durableBudgetRestartTested': False,
        'noClaimOfGeneralSuccessRate': True,
    }
    assert not changed and before == after, 'Production baseline changed during test-only work'
    write(args.out / 'summary.json', summary)
    write(args.out / 'model-results.json', rows)
    write(args.out / 'controlled-results.json', controlled)
    write(args.out / 'production-baseline-hashes.json', baseline)
    print(json.dumps(summary, ensure_ascii=False))


if __name__ == '__main__':
    main()
