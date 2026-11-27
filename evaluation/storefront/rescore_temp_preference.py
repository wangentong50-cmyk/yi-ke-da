"""Re-score saved evidence after the labelled-secondary oracle correction; never calls services."""
import argparse
import hashlib
import importlib.util
import json
from pathlib import Path
from preference_oracle import new_journey_checks

spec=importlib.util.spec_from_file_location('ev',Path(__file__).with_name('run.py'))
ev=importlib.util.module_from_spec(spec);spec.loader.exec_module(ev)


def main():
    parser=argparse.ArgumentParser();parser.add_argument('original',type=Path);args=parser.parse_args()
    raw=args.original.read_bytes();report=json.loads(raw.decode('utf-8-sig'))
    row=report['cases'][0]
    if row['caseId']!='PREF-03':raise ValueError('Only PREF-03 evidence can be rescored')
    saved=row['steps'][-1]['response'];index=ev.catalog_index(json.loads((args.original.parent/'catalog.json').read_text('utf-8-sig')))
    _,products=ev.grade_items(saved,index,category='TOP')
    if not products:raise ValueError('Saved new-journey response has no products to assess')
    row['checks']=[c for c in row['checks'] if c['name']!='新旅程允许明确寻找黑色衬衫']
    row['checks']+=new_journey_checks(ev.live.h.attachments(saved),products)
    row['status']=ev.status(row)
    report['scoringRevision']={'why':'普通黑色请求允许有证据且明确标注的黑色辅色补充；不等同所有主色必须黑。',
                               'sourceSha256':hashlib.sha256(raw).hexdigest(),
                               'newServiceCalls':0,'originalEvidencePreserved':True}
    out=args.original.with_name('rescored-v2.json');ev.dump(out,report)
    print('PREF-03 rescored:',row['status'],'saved:',out)


if __name__=='__main__':main()
