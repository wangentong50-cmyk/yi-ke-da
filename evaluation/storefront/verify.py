"""Record isolated grader/browser test executions; no real Agent/API calls."""
import hashlib
import json
import os
import pathlib
import re
import subprocess
import sys
from datetime import datetime, timezone

ROOT = pathlib.Path(__file__).resolve().parents[2]
OUT = ROOT / 'target/agent-evaluation-20261031/auxiliary'
OUT.mkdir(parents=True, exist_ok=True)
env = dict(os.environ, PYTHONIOENCODING='utf-8', NODE_PATH=str(ROOT / 'target/browser-probe/node_modules'))
commands = [
    ('judgeCounterexamples', 'OFFLINE_UNIT', [sys.executable, '-m', 'unittest', 'discover', '-s', 'evaluation/storefront', '-p', 'test_runner.py']),
    ('approvalUI', 'ISOLATED_BROWSER', ['node', '--test', '--test-reporter=tap', 'scripts/test-storefront-evaluation-review.cjs']),
    ('multiQuoteUI', 'SIMULATED_API_BROWSER', ['node', '--test', '--test-reporter=tap', 'scripts/test-storefront-multi-quotes-browser.cjs']),
]
result = {'at': datetime.now(timezone.utc).isoformat(), 'businessRequests': 0, 'tests': {}}
for name, kind, command in commands:
    run = subprocess.run(command, cwd=ROOT, env=env, capture_output=True, encoding='utf-8', errors='replace', timeout=120)
    output = run.stdout + run.stderr
    path = OUT / (name + '.log')
    path.write_text(output, encoding='utf-8')
    count = re.search(r'Ran (\d+) tests?', output) if kind == 'OFFLINE_UNIT' else re.search(r'# tests (\d+)', output)
    passed = int(count[1]) if count and run.returncode == 0 else None
    result['tests'][name] = {'kind': kind, 'exitCode': run.returncode, 'passed': passed, 'logSha256': hashlib.sha256(path.read_bytes()).hexdigest()}
    print(name, run.returncode, passed, flush=True)
(OUT / 'results.json').write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding='utf-8')
sys.exit(any(t['exitCode'] for t in result['tests'].values()))
