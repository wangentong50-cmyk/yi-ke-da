"""Evaluate human judgments against exported rankings; never infer human labels.

Gold rows: queryId, candidateId, grade (0..3), source=HUMAN, reviewer,
scene, style, split. Ranking rows: queryId, candidateIds (ordered).
Unjudged recommendations are reported and prevent a complete quality gate.
"""
import argparse
import json
import math
from pathlib import Path


def evaluate(gold, rankings, k=6):
    if k < 1:
        raise ValueError('k must be positive')
    judgments = {}
    for row in gold:
        if row.get('source') != 'HUMAN' or not row.get('reviewer'):
            raise ValueError('Every judgment requires HUMAN source and reviewer')
        grade = row.get('grade')
        if isinstance(grade, bool) or not isinstance(grade, int) or not 0 <= grade <= 3:
            raise ValueError('Human grade must be an integer from 0 to 3')
        q, c = str(row['queryId']), str(row['candidateId'])
        key = (q, c)
        if key in judgments:
            raise ValueError('Resolve duplicate/reviewer disagreements before evaluation')
        judgments[key] = row
    seen = set()
    details = []
    for ranking in rankings:
        q = str(ranking['queryId'])
        if q in seen:
            raise ValueError('Duplicate query ranking')
        seen.add(q)
        candidates = [str(c) for c in ranking['candidateIds'][:k]]
        if len(candidates) != len(set(candidates)):
            raise ValueError('Duplicate candidate in a ranking')
        relevant = [r for (qid, _), r in judgments.items() if qid == q]
        missing = [c for c in candidates if (q, c) not in judgments]
        row = dict(queryId=q, returned=len(candidates), judged=len(candidates)-len(missing),
                   unjudgedCandidateIds=missing, ndcg=None,
                   scene=relevant[0].get('scene', 'UNKNOWN') if relevant else 'UNKNOWN',
                   style=relevant[0].get('style', 'UNKNOWN') if relevant else 'UNKNOWN',
                   split=relevant[0].get('split', 'UNKNOWN') if relevant else 'UNKNOWN')
        if relevant and not missing and candidates:
            dcg = sum((2 ** judgments[(q, c)]['grade'] - 1) / math.log2(i + 2)
                      for i, c in enumerate(candidates))
            ideal = sorted((r['grade'] for r in relevant), reverse=True)[:k]
            idcg = sum((2 ** g - 1) / math.log2(i + 2) for i, g in enumerate(ideal))
            row['ndcg'] = dcg / idcg if idcg else 0.0
            row['allJudgedIrrelevant'] = idcg == 0
        details.append(row)
    valid = [r for r in details if r['ndcg'] is not None]
    groups = {}
    for field in ('scene', 'style', 'split'):
        groups[field] = {}
        for name in sorted({r[field] for r in details}):
            subset = [r for r in details if r[field] == name]
            measured = [r['ndcg'] for r in subset if r['ndcg'] is not None]
            groups[field][name] = dict(queries=len(subset), evaluated=len(measured),
                macroNdcg=sum(measured)/len(measured) if measured else None)
    return dict(k=k, queryCount=len(details), fullyJudgedQueries=len(valid),
        macroNdcg=sum(r['ndcg'] for r in valid)/len(valid) if valid else None,
        unjudgedReturned=sum(len(r['unjudgedCandidateIds']) for r in details),
        groups=groups, details=details,
        qualityGate='AWAITING_HUMAN_JUDGMENTS' if not details or len(valid)<len(details)
                    else 'REQUIRES_HELDOUT_COVERAGE_AND_BASELINE_COMPARISON',
        note='NDCG uses the supplied judged pool, not the entire catalog. Complete labels alone do not approve production.')


if __name__ == '__main__':
    p=argparse.ArgumentParser()
    p.add_argument('--gold', required=True, type=Path)
    p.add_argument('--rankings', required=True, type=Path)
    p.add_argument('--out', required=True, type=Path)
    p.add_argument('--k', type=int, default=6)
    a=p.parse_args()
    report=evaluate(json.loads(a.gold.read_text(encoding='utf-8-sig')),
                    json.loads(a.rankings.read_text(encoding='utf-8-sig')), a.k)
    a.out.parent.mkdir(parents=True, exist_ok=True)
    a.out.write_text(json.dumps(report, ensure_ascii=False, indent=2),encoding='utf-8')
    print(json.dumps({key:report[key] for key in ('queryCount','fullyJudgedQueries','macroNdcg','qualityGate')}))
