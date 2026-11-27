"""Merge batches, retain attempts, and regrade the documented NAVY alias bug.

Reads evidence only. Never sends an HTTP/model call or edits original run files.
"""
import argparse
import copy
import hashlib
import importlib.util
import json
import math
import pathlib
from collections import Counter
from datetime import datetime, timezone

spec = importlib.util.spec_from_file_location('evaluation_runner', pathlib.Path(__file__).with_name('run.py'))
runner = importlib.util.module_from_spec(spec)
spec.loader.exec_module(runner)


def summarize(paths):
    batches = [json.loads((p / 'results.json').read_text(encoding='utf-8')) for p in paths]
    first = batches[0]
    if any(b['approvalSha256'] != first['approvalSha256'] for b in batches):
        raise ValueError('Cannot merge runs approved against different scopes')
    by_id, attempts, grading_revisions, execution_issues, all_steps = {}, [], [], [], []
    for path, batch in zip(paths, batches):
        if not batch.get('finishedAt'):
            raise ValueError('Batch not finished: ' + str(path))
        for original in batch['cases']:
            row = copy.deepcopy(original)
            row['sourceRunId'] = batch['runId']
            row['sourceEvidence'] = str(path / 'cases' / (row['caseId'] + '.json'))
            all_steps.extend(row.get('steps', []))
            if row['status'] != 'BLOCKED_ADAPTER':
                attempts.append({'caseId': row['caseId'], 'runId': batch['runId'], 'status': row['status']})
            if row['caseId'] == 'COLOR-01' and row.get('products') and row.get('steps'):
                target = next((c for c in row['checks'] if c['name'] == '颜色替代提供实际主色且与目录相符'), None)
                matches = [a.get('candidateSnapshot', {}).get('colorMatch', {}) for a in runner.live.h.attachments(row['steps'][-1]['response'])]
                correct = len(matches) == len(row['products']) and all(runner.same_color(m.get('actualColor'), p['color_primary']) for m, p in zip(matches, row['products']))
                if target and target['status'] == 'FAIL' and correct:
                    target['status'] = 'PASS'
                    row['status'] = runner.status(row)
                    grading_revisions.append({'caseId': row['caseId'], 'sourceRunId': batch['runId'], 'oldStatus': original['status'], 'newStatus': row['status'], 'reason': '评分器误把目录DARK_BLUE与返回NAVY合法别名当差异；只重新评分现有证据，未重发任何业务请求。'})
            if row['caseId'] == 'SEARCH-02' and row.get('products'):
                actual = {runner.FAMILIES.get(p['color_primary'], p['color_primary']) for p in row['products']}
                row['checks'].append(runner.assertion('补充独立确认蓝色主色，不只确认牛仔/长度', actual <= {'BLUE'}, sorted(actual)))
                row['status'] = runner.status(row)
            if row['caseId'] == 'STATE-04' and row.get('steps'):
                sheets = [e['details'] for e in row['steps'][-1]['events'] if e['kind'] == 'SEARCH_SHEET_APPLIED']
                row['checks'].append(runner.assertion('确认执行合同的颜色组也已清除', bool(sheets) and not any(c.get('operation') == 'INCLUDE' for c in sheets[-1].get('colors', []))))
                row['status'] = runner.status(row)
            if row['caseId'] in ('STATE-03', 'STATE-08') and row.get('steps'):
                row['adapterVariant'] = 'TEXT_ALLOW_SEEN_NOT_BUTTON'
                row.setdefault('unassessed', []).append('原审核用例要求点击允许已看按钮；本批执行文字续接变体，不能把本结果当按钮路径结论。')
            if row['caseId'] == 'STATE-03':
                empty_check = next((c for c in row.get('checks', []) if c['name'] == '返回可选商品（HTTP 200不作为业务成功）' and c['status'] == 'FAIL'), None)
                if empty_check:
                    empty_check.update(name='未返回商品；待独立可满足性判定', status='UNASSESSED', actual='本次措辞把颜色升级为必须满足，缺独立确认可满足该严格策略的商品金标；不能仅因空结果判Agent失败。')
                    row['status'] = runner.status(row)
                    row['unassessed'].append('观察项：文字明确允许看过后，includeSeen仍false且返回空；需区分去重续接和严格颜色证据不足。')
                    grading_revisions.append({'caseId': row['caseId'], 'sourceRunId': batch['runId'], 'oldStatus': original['status'], 'newStatus': row['status'], 'reason': '空结果不能在缺独立可满足性gold时直接判错误空结果。保留空结果和includeSeen=false观察，待排查，不计通过。'})
            if row['caseId'] == 'OWN-04' and row.get('error') and 'PHOTO_CONFIRMATION_REQUIRED' in row['error']:
                row['errorClassification'] = 'EVALUATION_ADAPTER_INVALID_COLOR'
                row['error'] += '；评测器把黑白条纹确认码填成了未支持的BLACK_WHITE，应为MULTICOLOR；本次不是模型检索失败的证据。'
            if row.get('error') and 'PHOTO_CONSENT_REQUIRED' in row['error']:
                row['errorClassification'] = 'EVALUATION_FIXTURE_MISSING_CONSENT'
                row['error'] += '；该轮评测遗漏图片处理同意前置步骤，属于测试前置条件错误，不是Agent能力失败。'
            if row.get('error'):
                execution_issues.append({'caseId': row['caseId'], 'runId': batch['runId'], 'classification': row.get('errorClassification', 'UNCLASSIFIED_EXECUTION_ERROR'), 'message': row['error']})
            previous = by_id.get(row['caseId'])
            if previous and previous['status'] != 'BLOCKED_ADAPTER' and row['status'] == 'BLOCKED_ADAPTER':
                continue
            by_id[row['caseId']] = row
    rows = [by_id[i] for i in first.get('approvedCaseIds', list(by_id)) if i in by_id]
    steps = all_steps  # Include failed adapter attempts and their costs/latency.
    times = sorted(s['seconds'] for s in steps if isinstance(s.get('seconds'), (float, int)))
    models = [e['details'] for s in steps for e in s.get('events', []) if e['kind'] == 'MODEL_OUTPUT']
    usage_missing = sum(not v.get('usage') or not any(k in v['usage'] for k in ('promptTokens', 'completionTokens', 'totalTokens', 'inputTokens', 'outputTokens')) for v in models)
    return {
        'schemaVersion': 'storefront-live-evaluation-summary-v1',
        'runId': '20261031-first-approved-evaluation',
        'generatedAt': datetime.now(timezone.utc).isoformat(),
        'approvalSha256': first['approvalSha256'], 'reportId': first['reportId'],
        'sourceBatches': [{'runId': b['runId'], 'catalogSha256': b['catalogSha256'], 'runtime': b['runtime'], 'runnerSha256': b['runnerSha256'], 'resultsSha256': hashlib.sha256((p / 'results.json').read_bytes()).hexdigest()} for p, b in zip(paths, batches)],
        'counts': dict(Counter(r['status'] for r in rows)),
        'coverage': {'approved': len(first.get('approvedCaseIds', rows)), 'executedCases': len({a['caseId'] for a in attempts}), 'completedFullOracle': sum(r['status'] == 'PASS' for r in rows), 'businessSteps': len(steps)},
        'latency': {'unit': 'seconds', 'scope': 'observed HTTP business step, text/search/selection mixed; not TTFT', 'samples': len(times), 'p50': times[len(times) // 2] if times else None, 'p95': times[max(0, math.ceil(len(times) * .95) - 1)] if times else None},
        'modelCallsObserved': len(models), 'modelOutputsWithoutStandardTokenUsage': usage_missing,
        'cost': {'status': 'UNKNOWN_NOT_ZERO', 'reason': 'No complete provider token/billing data; excludes unobserved/async calls.'},
        'attempts': attempts, 'attemptCounts': dict(Counter(a['caseId'] for a in attempts)), 'gradingRevisions': grading_revisions, 'executionIssues': execution_issues,
        'limits': ['本轮没有真实语音音频、确定性故障注入和独立生成外观评分器；不提供这三项的通过率。', '商品属性为冻结目录标注，不能证明实物颜色准确；合成照片不能代表真实手机光照。', '同一批每例一次，未测pass^3可靠性；无既定性能门槛，不把基线时延判成性能通过。', 'UI浏览器测试使用模拟本地API，其结果单列，不能替代真实服务链路。', '文字允许已看变体与按钮续接分开；失败不会被其他场景成功抵消。'],
        'auxiliaryTests': json.loads((runner.ROOT / 'target/agent-evaluation-20261031/auxiliary/results.json').read_text(encoding='utf-8'))['tests'] if (runner.ROOT / 'target/agent-evaluation-20261031/auxiliary/results.json').exists() else {'status': 'NO_RECORDED_EXECUTION'},
        'cases': rows,
    }


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--runs', nargs='+', type=pathlib.Path, required=True)
    parser.add_argument('--out', type=pathlib.Path, required=True)
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    report = summarize(args.runs)
    runner.write_report(args.out, report)
    print(json.dumps({'counts': report['counts'], 'coverage': report['coverage'], 'report': str(args.out / 'report.html')}, ensure_ascii=False))
