"""Metric contract fixtures; these are not real human judgments or quality evidence."""
import importlib.util
import math
from pathlib import Path

spec=importlib.util.spec_from_file_location('ranking',Path(__file__).with_name('evaluate-fashion-ranking.py'))
module=importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)
fixture=[dict(queryId='fixture',candidateId='a',grade=3,source='HUMAN',reviewer='synthetic-contract-fixture',scene='test',style='test',split='test'),
         dict(queryId='fixture',candidateId='b',grade=1,source='HUMAN',reviewer='synthetic-contract-fixture',scene='test',style='test',split='test')]
perfect=module.evaluate(fixture,[dict(queryId='fixture',candidateIds=['a','b'])])
assert math.isclose(perfect['macroNdcg'],1.0)
reversed_order=module.evaluate(fixture,[dict(queryId='fixture',candidateIds=['b','a'])])
assert 0<reversed_order['macroNdcg']<1
missing=module.evaluate(fixture,[dict(queryId='fixture',candidateIds=['a','unknown'])])
assert missing['macroNdcg'] is None and missing['unjudgedReturned']==1
assert module.evaluate([],[])['qualityGate']=='AWAITING_HUMAN_JUDGMENTS'
for gold, rankings in [(fixture+fixture[:1],[]),
                       ([dict(fixture[0],source='MODEL')],[]),
                       (fixture,[dict(queryId='fixture',candidateIds=['a','a'])])]:
    try:module.evaluate(gold,rankings)
    except ValueError:pass
    else:raise AssertionError('Invalid evaluation input accepted')
print('ranking metric contracts: PASS (synthetic fixtures only)')
