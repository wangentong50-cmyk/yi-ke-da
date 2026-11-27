"""Compare saved Maven reports with the immutable pre-change baseline, without API calls."""
import argparse,json,pathlib,re,xml.etree.ElementTree as ET

def read(directory):
    totals={k:0 for k in ('tests','failures','errors','skipped')};failed={}
    for file in directory.glob('TEST-*.xml'):
        suite=ET.parse(file).getroot()
        for key in totals:totals[key]+=int(suite.get(key,'0'))
        for case in suite.findall('testcase'):
            problem=case.find('failure')
            if problem is None:problem=case.find('error')
            if problem is not None:
                method=case.get('classname','')+'.'+re.sub(r'\[.*$','',case.get('name',''))
                failed.setdefault(method,[]).append({'case':case.get('name'),'type':problem.get('type'),'message':problem.get('message','')[:1000]})
    return totals,failed

def main():
    parser=argparse.ArgumentParser();parser.add_argument('--baseline',type=pathlib.Path,required=True);parser.add_argument('--current',type=pathlib.Path,required=True);parser.add_argument('--out',type=pathlib.Path,required=True);args=parser.parse_args()
    before,b=read(args.baseline);after,a=read(args.current)
    result={'comparison':'class + method, parameter indices excluded because older parameterized fixtures are not stably ordered',
        'baseline':before,'current':after,'newFailingMethods':{k:a[k] for k in sorted(a.keys()-b.keys())},'fixedMethods':sorted(b.keys()-a.keys()),
        'commonFailingMethods':len(a.keys()&b.keys()),'remainingFailingMethods':a}
    args.out.parent.mkdir(parents=True,exist_ok=True);args.out.write_text(json.dumps(result,ensure_ascii=False,indent=2),encoding='utf-8')
    print(json.dumps({'baseline':before,'current':after,'newFailingMethods':len(result['newFailingMethods']),'fixedMethods':len(result['fixedMethods'])}))
if __name__=='__main__':main()
