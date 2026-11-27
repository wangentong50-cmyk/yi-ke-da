"""Validate a completed human blind review and unblind using its independent key."""
import argparse
import hashlib
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
STRATEGIES = {'CURRENT_095_UNION', 'RRF_TOP_30'}


def read(path):
    return json.loads(path.read_text(encoding='utf-8'))


def score(ratings_path, key_path, cases_path, report_path):
    ratings, key, public = read(ratings_path), read(key_path), read(cases_path)
    report = read(report_path)
    if ratings.get('version') != 'fashion-blind-ratings-v1' or ratings.get('source') != 'HUMAN':
        raise ValueError('Only an explicitly submitted human review is accepted; UI_TEST is excluded')
    if not (ratings['datasetId'] == key['datasetId'] == public['datasetId']):
        raise ValueError('Ratings, questions, and answer key belong to different datasets')
    if hashlib.sha256(report_path.read_bytes()).hexdigest() != key['sourceReportSha256']:
        raise ValueError('The original paired report no longer matches the answer key')
    question_ids = [q['questionId'] for q in public['questions']]
    submitted_ids = [q['questionId'] for q in ratings['judgments']]
    mapped_ids = [q['questionId'] for q in key['questions']]
    for ids in (question_ids, submitted_ids, mapped_ids):
        if len(ids) != len(set(ids)) or set(ids) != set(question_ids):
            raise ValueError('Each question must occur exactly once in questions, key, and ratings')
    questions = {q['questionId']: q for q in public['questions']}
    mappings = {q['questionId']: q for q in key['questions']}
    snapshots = {q['caseId']: q for q in report['cases']}
    all_counts = {s: 0 for s in STRATEGIES}
    all_counts['TIE'] = 0
    changed_counts = dict(all_counts)
    controls = {'questions': 0, 'ties': 0, 'nonTieChoices': 0}
    rows = []
    for rating in ratings['judgments']:
        qid = rating['questionId']
        mapping, question = mappings[qid], questions[qid]
        source = snapshots[mapping['sourceCaseId']]
        if {mapping['left'], mapping['right']} != STRATEGIES:
            raise ValueError('Unexpected strategy mapping')
        if question['prompt'] != source['originalQuery']:
            raise ValueError('Question does not match its original query')
        if any(mapping[name] != source[name] for name in ('baselineFinalIds', 'rrfFinalIds')):
            raise ValueError('Final candidate identities changed since the answer key was saved')
        field = {'CURRENT_095_UNION': 'baselineFinalCandidates', 'RRF_TOP_30': 'rrfFinalCandidates'}
        for side in ('left', 'right'):
            original = source[field[mapping[side]]]
            if len(question[side]) != 6 or [c['imageKey'] for c in question[side]] != [
                    key['candidateCodes'][c['candidateCode']] for c in original]:
                raise ValueError('Public candidate identities/order do not match the frozen result')
        identical = source['baselineFinalIds'] == source['rrfFinalIds']
        if identical != mapping['finalListsIdentical']:
            raise ValueError('Control classification does not match the frozen result')
        choice = rating['choice']
        if choice not in ('LEFT', 'RIGHT', 'TIE'):
            raise ValueError('A completed review requires LEFT, RIGHT, or TIE for every question')
        winner = 'TIE' if choice == 'TIE' else mapping[choice.lower()]
        all_counts[winner] += 1
        if identical:
            controls['questions'] += 1
            controls['ties' if choice == 'TIE' else 'nonTieChoices'] += 1
        else:
            changed_counts[winner] += 1
        rows.append(dict(questionId=qid, prompt=question['prompt'], left=mapping['left'],
                         right=mapping['right'], choice=choice, reportedWinner=winner,
                         finalListsIdentical=identical, reason=rating.get('reason', ''),
                         strategyComparisonEligible=not identical))
    return dict(version='fashion-blind-results-v1', datasetId=ratings['datasetId'],
                completedAtUtc=ratings['completedAtUtc'], source='HUMAN',
                sourceReportSha256=key['sourceReportSha256'],
                ratingsSha256=hashlib.sha256(ratings_path.read_bytes()).hexdigest(),
                questionCount=len(rows), reportedChoicesAllQuestions=all_counts,
                differentFinalListsQuestionCount=sum(not q['finalListsIdentical'] for q in rows),
                choicesOnDifferentFinalLists=changed_counts, identicalListControls=controls,
                judgments=rows,
                limitations=['One reviewer, six fixed engineering cases, two different result pairs.',
                             'Set-level preferences do not provide item relevance grades or nDCG.',
                             'A non-tie choice on identical lists is not evidence of a strategy advantage.',
                             'No production fusion or reranking rule was changed.'])


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('ratings', type=Path)
    parser.add_argument('--key', type=Path, default=ROOT/'.planning/2026-10-10-dual-recall-blind-review/answer-key.json')
    parser.add_argument('--cases', type=Path, default=ROOT/'docs/evaluation/dual-recall-20261010/blind-review/blind-cases.json')
    parser.add_argument('--report', type=Path, default=ROOT/'docs/evaluation/dual-recall-20261010/paired-report.json')
    parser.add_argument('--out', type=Path, required=True)
    args = parser.parse_args()
    result = score(args.ratings, args.key, args.cases, args.report)
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding='utf-8')
    print(json.dumps({k: result[k] for k in ('datasetId', 'questionCount', 'reportedChoicesAllQuestions',
          'differentFinalListsQuestionCount', 'choicesOnDifferentFinalLists', 'identicalListControls')},
          ensure_ascii=False, indent=2))
