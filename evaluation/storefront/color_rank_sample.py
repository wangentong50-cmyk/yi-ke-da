"""Exercise varied color requests on isolated live storefront journeys.

Catalog labels and returned metadata are evidence, not measured fabric-color truth.
No image generation, customer session, or preference mutation is used.
"""
import argparse
import hashlib
import importlib.util
import json
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location('storefront_eval', Path(__file__).with_name('run.py'))
ev = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ev)
m = ev.live
QUERIES = [
    ('indigo', '找一件靛蓝色上衣，允许相近颜色替代，不试穿。'),
    ('mint', '找一件薄荷绿上衣，允许相近颜色替代，不试穿。'),
    ('light-red', '找一件淡红色上衣，没有的话可以给红色系替代，不要粉色，不试穿。'),
    ('cream', '找一件米白色上衣，允许相近颜色替代，不试穿。'),
    ('burgundy', '找一件酒红色上衣，允许相近颜色替代，不试穿。'),
    ('light-blue', '找一件浅蓝色上衣，允许相近颜色替代，不试穿。'),
    ('dark-green', '找一件深绿色上衣，允许相近颜色替代，不试穿。'),
    ('light-purple', '找一件浅紫色上衣，允许相近颜色替代，不试穿。'),
    ('brown', '找一条棕色长裤，允许相近颜色替代，不试穿。'),
    ('red-or-blue', '找几件红色或者蓝色的上衣，希望两种都有，不试穿。'),
]

def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('--only',action='append',choices=[key for key,_ in QUERIES])
    parser.add_argument('--repeat',type=int,default=1,choices=range(1,6))
    args=parser.parse_args()
    out=ROOT/'target/storefront-eval-20261101'/'color-samples'/datetime.now().strftime('%Y%m%d-%H%M%S')
    out.mkdir(parents=True)
    catalog=ev.freeze_catalog();index=ev.catalog_index(catalog)
    ev.dump(out/'catalog.json',catalog)
    report={'startedAt':datetime.now(timezone.utc).isoformat(),
            'runtime':json.loads((ROOT/'target/runtime/preview-8092.metadata.json').read_text(encoding='utf-8-sig')),
            'catalogSha256':hashlib.sha256((out/'catalog.json').read_bytes()).hexdigest(),
            'limits':'目录标签不是实物颜色金标；没有独立真值时不判定无货或视觉排序准确。', 'cases':[]}
    for key,query in QUERIES:
      if args.only and key not in args.only:continue
      for trial in range(1,args.repeat+1):
        case={'name':key,'trial':trial,'query':query,'status':'PARTIAL'}
        try:
            with m.fixtures.test_device() as token:
                c=m.h.Client(token)
                try:
                    c.start();rid,response,elapsed=m.send(c,text_value=query)
                    checks,products=ev.grade_items(response,index,category='BOTTOM' if key=='brown' else 'TOP')
                    artifacts=m.h.attachments(response)
                    case.update(requestId=rid,seconds=elapsed,checks=checks,products=products,
                                responseText=m.text(response),
                                matchMetadata=[(x.get('candidateSnapshot') or {}).get('colorMatch') for x in artifacts])
                    case['status']='FAIL' if any(x['status']=='FAIL' for x in checks) else 'PARTIAL'
                    case['unassessed']=['近色排序、标注与实际视觉一致性未有独立商品真值。']
                finally:c.close()
        except Exception as exc:
            case.update(status='ERROR_EXECUTION',error=ev.sanitize(str(exc))[:1000])
        report['cases'].append(case);ev.dump(out/'results.json',ev.sanitize(report))
        print(key,'trial',trial,case['status'],'items',len(case.get('products',[])),flush=True)
    report['finishedAt']=datetime.now(timezone.utc).isoformat();ev.dump(out/'results.json',ev.sanitize(report));print(out,flush=True)

if __name__=='__main__':main()
