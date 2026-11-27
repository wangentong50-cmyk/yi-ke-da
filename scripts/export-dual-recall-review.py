"""Export measured fusion results and unfilled human judgments from a saved public snapshot."""
import argparse
import csv
import hashlib
import json
from pathlib import Path


def export(report_path, output):
    raw = report_path.read_bytes()
    report = json.loads(raw)
    if report['version'] != 'dual-recall-frozen-lanes-v2':
        raise ValueError('A v2 report with catalog snapshots is required')
    output.mkdir(parents=True, exist_ok=True)
    looks = {entry['look']['id']: entry['look'] for entry in report['catalogSnapshot']}
    rows, judgments, baseline_rankings, rrf_rankings = [], [], [], []
    excluded_final = 0
    retained_final = 0
    for case in report['cases']:
        q = case['caseId']
        eligible = {hit['candidateId']: hit for lane in ('originalHits', 'knowledgeHits')
                    for hit in case[lane] if hit['hardMatched']}
        baseline, rrf = case['baselineFinalIds'], case['rrfFinalIds']
        admitted = set(case['rrfAdmittedIds'])
        if len(eligible) != case['eligibleUnion'] or len(eligible) - len(admitted) != case['rrfTrimmed']:
            raise ValueError(f'{q}: inconsistent admission counts')
        if len(baseline) != len(set(baseline)) or len(rrf) != len(set(rrf)):
            raise ValueError(f'{q}: duplicate final candidate')
        if not set(rrf) <= admitted <= eligible.keys() or not set(baseline) <= eligible.keys():
            raise ValueError(f'{q}: final candidates escaped their frozen eligible pool')
        excluded = set(baseline) - admitted
        excluded_final += len(excluded)
        retained_final += len(set(baseline) & set(rrf))
        rows.append(dict(caseId=q, originalHits=len(case['originalHits']),
                         knowledgeHits=len(case['knowledgeHits']), eligibleUnion=len(eligible),
                         admitted=len(admitted), trimmed=case['rrfTrimmed'],
                         finalSetChanged=case['finalSetChanged'],
                         finalOrderChanged=case['finalOrderChanged'],
                         baselineFinalExcludedByAdmission=len(excluded),
                         lostBaselineFinalIds=' | '.join(case['lostBaselineFinalIds']),
                         introducedRrfFinalIds=' | '.join(case['introducedRrfFinalIds']),
                         vectorOriginalMs=case['vectorOriginalMs'],
                         vectorKnowledgeMs=case['vectorKnowledgeMs'],
                         baselineHarnessMs=case['baselineRankMs'],
                         rrfFusionMs=case['rrfFusionMs'], rrfHarnessMs=case['rrfRankMs']))
        baseline_rankings.append(dict(queryId=q, candidateIds=baseline))
        rrf_rankings.append(dict(queryId=q, candidateIds=rrf))
        # Stable shuffled order, with no strategy, fusion score or rank shown to the reviewer.
        for candidate_id in sorted(eligible, key=lambda c: hashlib.sha256(f'{q}/{c}'.encode()).hexdigest()):
            hit = eligible[candidate_id]
            look = looks[hit['lookId']]
            garment = next(g for g in look['garments'] if g['itemIndex'] == hit['itemIndex'])
            judgments.append(dict(queryId=q, candidateId=candidate_id, grade=None,
                                  source='HUMAN', reviewer='', query=case['originalQuery'],
                                  scene='COMMUTE' if '通勤' in case['originalQuery'] else 'DAILY',
                                  style='UNKNOWN', split='ENGINEERING_FIXTURE',
                                  displayName=garment['displayName'], category=garment['categoryCode'],
                                  color=garment['colorPrimary'], fit=garment['fitCode'],
                                  imageSourcePath=garment['cutoutSourcePath'],
                                  imageSha256=garment['cutoutSha256'], notes=''))
            judgments[-1].update(imageAssetId=garment['cutoutAssetId'],
                                 imageAssetVersion=garment['cutoutAssetVersion'],
                                 referenceImageAssetId=look['imageAssetId'],
                                 referenceSourceFileName=look['sourceFileName'])
    total_union = sum(row['eligibleUnion'] for row in rows)
    total_admitted = sum(row['admitted'] for row in rows)
    total_final = sum(len(row['candidateIds']) for row in baseline_rankings)
    diagnostics = [case[lane] for case in report['cases']
                   for lane in ('originalVectorDiagnostics', 'knowledgeVectorDiagnostics')]
    metrics = dict(caseCount=len(rows), vectorLanes=len(diagnostics),
                   liveVectorLanes=sum(d['execution'] == 'LIVE_VECTOR' for d in diagnostics),
                   returnedVectorDocuments=sum(d['returnedDocuments'] for d in diagnostics),
                   provenanceRejected=sum(d['provenanceRejected'] for d in diagnostics),
                   hardCriteriaRejected=sum(d['hardCriteriaRejected'] for d in diagnostics),
                   eligibleCandidateQueryPairs=total_union, admittedCandidateQueryPairs=total_admitted,
                   trimmedCandidateQueryPairs=total_union-total_admitted,
                   admissionRetentionRatio=total_admitted/total_union if total_union else None,
                   casesWithFinalSetChange=sum(row['finalSetChanged'] for row in rows),
                   casesWithFinalOrderChange=sum(row['finalOrderChanged'] for row in rows),
                   finalCandidatesPerVariant=total_final,
                   retainedBaselineFinalCandidateQueryPairs=retained_final,
                   baselineFinalExcludedByAdmission=excluded_final,
                   sharedVectorMs=sum(c['vectorOriginalMs']+c['vectorKnowledgeMs'] for c in report['cases']),
                   qualityStatus=report['qualityStatus'], ndcg=None, relevantCatalogRecall=None,
                   latencyConclusion='UNMEASURED_PRODUCTION_LATENCY',
                   reportSha256=hashlib.sha256(raw).hexdigest(),
                   note='Admission retention and baseline survival are counts, not recommendation quality.')
    with (output/'case-summary.csv').open('w', newline='', encoding='utf-8-sig') as f:
        writer = csv.DictWriter(f, fieldnames=list(rows[0]))
        writer.writeheader()
        writer.writerows(rows)
    for name, data in [('metrics.json', metrics), ('baseline-rankings.json', baseline_rankings),
                       ('rrf-rankings.json', rrf_rankings), ('judgments-template.json', judgments)]:
        (output/name).write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding='utf-8')
    return metrics


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--report', type=Path, default=Path('target/dual-recall-comparison/paired-report.json'))
    parser.add_argument('--out', type=Path, default=Path('target/dual-recall-comparison/review'))
    args = parser.parse_args()
    print(json.dumps(export(args.report, args.out), ensure_ascii=False, indent=2))
