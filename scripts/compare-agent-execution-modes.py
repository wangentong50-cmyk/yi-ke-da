"""Frozen, paired four-arm release evidence. No provider calls or customer writes.
--require-admitted exits 2 for missing/failed evidence; ordinary inspection exits 0.
Human labels must be produced by a separate blind review, never by this script.
"""
import argparse, collections, datetime, hashlib, json, math, pathlib, random, statistics
ROOT = pathlib.Path(__file__).resolve().parents[1]
POLICY = json.loads((ROOT/'src/main/resources/agent-expert-admission-policy.json').read_text(encoding='utf-8'))
MODES = set(POLICY['requiredModes'])
SIMPLE_MODES = MODES - {'LLM_CHILDREN'}

def positive(v):
    return isinstance(v, (int, float)) and not isinstance(v, bool) and math.isfinite(v) and v > 0

def nonnegative(v):
    return isinstance(v, (int, float)) and not isinstance(v, bool) and math.isfinite(v) and v >= 0

def timestamp(v):
    try:
        value = datetime.datetime.fromisoformat(v.replace('Z', '+00:00'))
        return value if value.tzinfo is not None else None
    except (TypeError, ValueError, AttributeError):
        return None

def digest(v):
    return hashlib.sha256(json.dumps(v, sort_keys=True, ensure_ascii=False, separators=(',', ':')).encode()).hexdigest()

def interval(groups, baseline):
    # Resample independent source groups, never count repeats of one photo as independent tasks.
    diffs = [statistics.mean(int(r['LLM_CHILDREN']['accepted'])-int(r[baseline]['accepted']) for r in cases)
             for cases in groups.values()]
    rng = random.Random(20261005)
    samples = sorted(statistics.mean(rng.choices(diffs, k=len(diffs))) for _ in range(POLICY['bootstrapSamples']))
    tail = (1-POLICY['confidenceLevel'])/2
    return {'method': 'paired-source-group-percentile-bootstrap', 'groups': len(diffs),
            'confidenceLevel': POLICY['confidenceLevel'], 'meanGain': statistics.mean(diffs),
            'lower': samples[math.floor(tail*(len(samples)-1))],
            'upper': samples[math.ceil((1-tail)*(len(samples)-1))], 'seed': 20261005}

def development_baseline(rows, manifest, frozen):
    errors=[];groups=collections.defaultdict(dict);sources=set()
    if not isinstance(rows,list) or not rows:return None,set(),['Raw development runs required']
    if digest(rows)!=manifest.get('developmentRunsHash'):errors.append('Development runs differ from frozen evidence')
    for r in rows:
        if not isinstance(r,dict) or r.get('mode') not in SIMPLE_MODES or not r.get('caseId'):
            errors.append('Invalid development run');continue
        g=groups[r['caseId']]
        if r['mode'] in g:errors.append('Duplicate development case/mode')
        g[r['mode']]=r
        ran=timestamp(r.get('runAt'))
        if (r.get('datasetHash')!=manifest.get('developmentDatasetHash') or r.get('split')!='DEVELOPMENT'
            or not ran or not frozen or ran>=frozen or r.get('reviewSource')!='HUMAN'
            or r.get('blindReview') is not True or not r.get('reviewer') or not isinstance(r.get('accepted'),bool)
            or not positive(r.get('elapsedMs')) or not nonnegative(r.get('cost')) or not r.get('pricingSource')
            or r.get('usageReported') is not True or r.get('catalogHash')!=manifest.get('catalogHash')):
            errors.append('Development review, timing, price or version missing')
        if r.get('sourceGroup'):sources.add(r['sourceGroup'])
    for key,g in groups.items():
        if set(g)!=SIMPLE_MODES:errors.append(key+': incomplete development strategies')
        for field in ('inputHash','poolHash','sourceGroup'):
            if len({r.get(field) for r in g.values()})!=1 or not next(iter(g.values())).get(field):errors.append(key+': unequal development '+field)
    if len(sources)<POLICY['minimumDevelopmentGroups']:errors.append('Insufficient independent development groups')
    if errors:return None,sources,errors
    def score(mode):
        values=[g[mode] for g in groups.values()]
        return (-statistics.mean(int(r['accepted']) for r in values),statistics.mean(r['cost'] for r in values),
                sorted(r['elapsedMs'] for r in values)[math.ceil(len(values)*.95)-1],mode)
    return min(SIMPLE_MODES,key=score),sources,[]

def compare(rows, manifest=None, triggers=None, development=None):
    groups = collections.defaultdict(dict); errors = []; currencies = set(); independent = collections.defaultdict(list)
    manifest = manifest or {}; triggers = triggers or []
    frozen = timestamp(manifest.get('frozenAt'))
    best = manifest.get('simplifiedBaseline')
    computed_best,development_sources,development_errors=development_baseline(development,manifest,frozen)
    errors.extend(development_errors)
    if computed_best is not None and computed_best!=best:errors.append('Frozen simplified baseline is not strongest on development evidence')
    if manifest.get('policyVersion') != POLICY['version'] or best not in SIMPLE_MODES:
        errors.append('Frozen policy and simpler baseline required')
    if (not frozen or not manifest.get('developmentDatasetHash') or not manifest.get('heldoutDatasetHash')
            or manifest.get('developmentDatasetHash') == manifest.get('heldoutDatasetHash')):
        errors.append('Independent development/heldout manifests required')
    for row in rows:
        if not isinstance(row, dict) or row.get('mode') not in MODES or not row.get('caseId'):
            errors.append('Invalid case/mode'); continue
        key = str(row['caseId'])
        if row['mode'] in groups[key]:
            errors.append(key+': duplicate case/mode'); continue
        groups[key][row['mode']] = row
    for key, g in groups.items():
        if set(g) != MODES:
            errors.append(key+': missing mode'); continue
        for field in ('inputHash', 'poolHash', 'catalogHash', 'sourceGroup'):
            if len({r.get(field) for r in g.values()}) != 1 or not next(iter(g.values())).get(field):
                errors.append(key+': unequal or missing '+field)
        for r in g.values():
            if r.get('catalogHash')!=manifest.get('catalogHash'):errors.append(key+': experiment catalog mismatch')
            if r.get('sourceGroup') in development_sources:errors.append(key+': development/heldout source leakage')
            if r.get('datasetHash') != manifest.get('heldoutDatasetHash') or r.get('split') != 'HOLDOUT':
                errors.append(key+': heldout binding missing')
            run_at = timestamp(r.get('runAt'))
            if not frozen or not run_at or run_at <= frozen:
                errors.append(key+': run predates freeze or timestamp missing')
            if r.get('measurementScope') != 'END_TO_END': errors.append(key+': end-to-end measurement missing')
            if r.get('customerWrites') != 0 or r.get('contractViolations') != 0: errors.append(key+': unsafe or invalid run')
            if (r.get('reviewSource') != 'HUMAN' or not r.get('reviewer') or r.get('blindReview') is not True
                    or not isinstance(r.get('accepted'), bool)):
                errors.append(key+': blind human quality missing')
            if (not all(positive(r.get(k)) for k in ('elapsedMs', 'modelRequests'))
                    or not all(nonnegative(r.get(k)) for k in ('totalTokens','cost'))
                    or r.get('usageReported') is not True or not r.get('pricingSource') or not r.get('currency')):
                errors.append(key+': provider usage/priced cost missing')
            if (r.get('totalTokens')==0 or r.get('cost')==0) and not r.get('zeroUsageReceipt'):
                errors.append(key+': zero usage/cost requires provider confirmation')
            if r.get('currency'): currencies.add(r['currency'])
        independent[next(iter(g.values())).get('sourceGroup', key)].append(g)
    if len(currencies) != 1: errors.append('Single priced currency required')
    if len(groups) < POLICY['minimumPairedCases'] or len(independent) < POLICY['minimumIndependentGroups']:
        errors.append('Insufficient independent paired heldout tasks')
    trigger_errors = 0
    seen_triggers = set()
    for t in triggers:
        if (not isinstance(t, dict) or not t.get('caseId') or t['caseId'] in seen_triggers
                or t.get('reviewSource') != 'HUMAN' or not t.get('reviewer')
                or t.get('expected') not in {'DIRECT', 'CLARIFY', 'EXPERT'}
                or t.get('actual') not in {'DIRECT', 'CLARIFY', 'EXPERT'}
                or not isinstance(t.get('extraModelRequests'), int) or isinstance(t.get('extraModelRequests'), bool)
                or t['extraModelRequests'] < 0):
            errors.append('Invalid trigger evidence'); continue
        seen_triggers.add(t['caseId'])
        ran=timestamp(t.get('runAt'))
        if (t.get('datasetHash')!=manifest.get('triggerDatasetHash') or not manifest.get('triggerDatasetHash')
            or t.get('catalogHash')!=manifest.get('catalogHash') or not t.get('inputHash')
            or not t.get('sourceGroup') or t.get('sourceGroup') in development_sources or not ran or not frozen or ran<=frozen):
            errors.append(t['caseId']+': frozen trigger set, source and catalog binding required')
        trigger_errors += t['expected'] != t['actual']
        if t['expected'] in {'DIRECT', 'CLARIFY'} and t['extraModelRequests'] != 0:
            errors.append(t['caseId']+': unnecessary expert calls')
    if len(triggers) < POLICY['minimumTriggerCases'] or {t.get('expected') for t in triggers if isinstance(t,dict)} != {'DIRECT','CLARIFY','EXPERT'}:
        errors.append('Trigger evidence must cover direct, clarify and expert tasks')
    if triggers and trigger_errors/len(triggers) > POLICY['maximumTriggerErrorRate']:
        errors.append('Trigger error rate exceeded')
    report = {'policyVersion': POLICY['version'], 'pairedCases': len(groups), 'independentGroups': len(independent),
              'errors': errors, 'modes': {}, 'decision': 'KEEP_CURRENT_MODE', 'thresholds': POLICY,
              'evidenceHash': digest({'runs':rows, 'manifest':manifest, 'triggers':triggers,'development':development}),
              'simplifiedBaseline': best, 'computedSimplifiedBaseline':computed_best, 'confidenceIntervals': {},
              'triggerCases':len(triggers), 'triggerErrors':trigger_errors}
    for mode in sorted(MODES):
        records = [g[mode] for g in groups.values() if mode in g]
        latency = sorted(r['elapsedMs'] for r in records if positive(r.get('elapsedMs')))
        def avg(key):
            return statistics.mean(r[key] for r in records) if records and all(nonnegative(r.get(key)) for r in records) else None
        report['modes'][mode] = {'runs': len(records), 'p95Ms': latency[math.ceil(len(latency)*.95)-1] if latency else None,
                                'averageModelRequests':avg('modelRequests'), 'averageTokens':avg('totalTokens'),
                                'averageCost':avg('cost'), 'acceptedRate':sum(r.get('accepted') is True for r in records)/len(records) if records and not errors else None}
    if not errors:
        candidate = report['modes']['LLM_CHILDREN']
        for baseline in sorted({'DIRECT', best}):
            base = report['modes'][baseline]; ci = interval(independent, baseline)
            report['confidenceIntervals'][baseline] = ci
            checks = {
                'qualityGain': candidate['acceptedRate']-base['acceptedRate']+1e-9 >= POLICY['minimumAcceptanceGain'],
                'groupQualityGain': ci['meanGain']+1e-9 >= POLICY['minimumAcceptanceGain'],
                'confidence': ci['lower'] > 0,
                'latency': candidate['p95Ms'] <= min(POLICY['maximumLatencyP95Ms'], base['p95Ms']*POLICY['maximumLatencyRatio']),
                'calls': candidate['averageModelRequests'] <= base['averageModelRequests']*POLICY['maximumModelCallRatio'],
                'tokens': candidate['averageTokens'] <= base['averageTokens']*POLICY['maximumTokenRatio'],
                'cost': candidate['averageCost'] <= base['averageCost']*POLICY['maximumCostRatio']}
            errors.extend(baseline+': '+k+' gate failed' for k,v in checks.items() if not v)
        if not errors: report['decision'] = 'ELIGIBLE_FOR_ISOLATED_CANARY'
    return report

if __name__ == '__main__':
    p = argparse.ArgumentParser(); p.add_argument('--runs', type=pathlib.Path, required=True)
    p.add_argument('--manifest', type=pathlib.Path, required=True); p.add_argument('--triggers', type=pathlib.Path, required=True)
    p.add_argument('--development',type=pathlib.Path,required=True)
    p.add_argument('--out', type=pathlib.Path, default=pathlib.Path('target/agent-mode-comparison.json'))
    p.add_argument('--require-admitted', action='store_true'); args=p.parse_args()
    result=compare(json.loads(args.runs.read_text(encoding='utf-8')), json.loads(args.manifest.read_text(encoding='utf-8')),
                   json.loads(args.triggers.read_text(encoding='utf-8')),json.loads(args.development.read_text(encoding='utf-8')))
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding='utf-8'); print(result['decision'])
    raise SystemExit(2 if args.require_admitted and result['decision']!='ELIGIBLE_FOR_ISOLATED_CANARY' else 0)
