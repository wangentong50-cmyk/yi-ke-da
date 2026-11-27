"""Collect existing real showcase evidence; never manufacture a passing result."""
import datetime
import hashlib
import json
import pathlib
import re

ROOT = pathlib.Path(__file__).resolve().parents[1]


def read(path):
    return json.loads((ROOT / path).read_text(encoding='utf-8-sig'))


def main():
    runtime = read('target/runtime/preview-8092.metadata.json')
    jar = pathlib.Path(runtime['RuntimeJar'])
    assert hashlib.sha256(jar.read_bytes()).hexdigest() == runtime['JarSha256']
    log = (ROOT / 'target/showcase-full-verify.log').read_text(encoding='utf-8-sig')
    matches = re.findall(r'Tests run: (\d+), Failures: (\d+), Errors: (\d+), Skipped: (\d+)\s*$', log, re.M)
    assert matches and 'BUILD SUCCESS' in log
    total, failures, errors, skipped = map(int, matches[-1])
    assert failures == errors == 0
    journeys = {}
    for case in ('retained', 'own'):
        d = read(f'target/showcase-acceptance/{case}.json')
        assert d['status'] == 'PASS' and all(c['passed'] for c in d['checks'])
        assert d['runtime']['JarSha256'] == runtime['JarSha256']
        journeys[case] = {'status': d['status'], 'checks': [c['name'] for c in d['checks']]}
    single = read('target/single-tryon-live-report.json')
    assert len(single) == 12 and all(single.values())
    feedback = read('target/storefront-feedback-live-report.json')
    assert len(feedback) == 8 and all(feedback.values())
    assert 'FEEDBACK_LIVE_ALL_PASS' in (ROOT / 'target/showcase-feedback-current.log').read_text(encoding='utf-8-sig')
    rows = read('target/expert-live-mode-runs.json')
    expert = read('target/expert-live-checks.json')
    assert len(rows) == 16
    assert all(expert[k] for k in ('realProviderAndCatalog', 'resultReuseAfterStoreRecreation', 'atomicClaimAndCompletion', 'ownerIsolation'))
    assert all(r['contractViolations'] == 0 and r['customerWrites'] == 0 for r in rows)
    multi = next(r for r in rows if r['caseId'] == 'case-1' and r['mode'] == 'LLM_CHILDREN')
    assert multi['status'] == 'PASS' and multi['modelRequests'] >= 2
    browser = read('target/showcase-acceptance/browser.json')
    assert browser['runtime']['JarSha256'] == runtime['JarSha256'] and all(browser['checks'].values())
    paths = ['target/showcase-full-verify.log', 'target/expert-live-mode-runs.json',
             'target/expert-live-checks.json', 'target/showcase-acceptance/retained.json',
             'target/showcase-acceptance/own.json', 'target/single-tryon-live-report.json',
             'target/storefront-feedback-live-report.json', 'target/showcase-feedback-current.log',
             'target/showcase-acceptance/browser.json', 'target/showcase-acceptance/browser-current.jpg',
             'target/showcase-acceptance/own-tryon.png', 'target/single-tryon-top.png',
             'target/single-tryon-bottom.png', 'target/single-tryon-outfit.png']
    report = {
        'status': 'READY_FOR_HUMAN_SHOWCASE_ACCEPTANCE',
        'scope': 'PERSONAL_LOCAL_SHOWCASE', 'productionApproval': False,
        'observedAt': datetime.datetime.now(datetime.timezone.utc).isoformat(),
        'runtime': runtime,
        'fullRegression': {'total': total, 'passed': total - skipped, 'skipped': skipped, 'failures': failures, 'errors': errors},
        'journeys': journeys, 'singleAndOutfitTryon': single, 'feedbackAndMemory': feedback,
        'expertContractProbe': {'cases': 4, 'modes': 4, 'rows': len(rows),
                               'realStylistCriticPassed': True, 'persistentReplayAndOwnerIsolationPassed': True,
                               'humanQualityReviewed': False, 'statisticalQualityGainEstablished': False},
        'browser': browser['checks'], 'realProvidersUsed': True, 'verifiedBilling': False,
        'humanAcceptancePending': ['推荐审美与个人偏好', '本人照片的衣物还原与人物保持', '真实摄像头和麦克风设备体验', '完整操作体验'],
        'evidence': [{'path': p, 'sha256': hashlib.sha256((ROOT / p).read_bytes()).hexdigest()} for p in paths],
    }
    out = ROOT / 'target/showcase-acceptance/summary.json'
    out.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
    print(report['status'])
    print(json.dumps(report['fullRegression']))


if __name__ == '__main__':
    main()
