"""Isolated real storefront cases added after the initial reviewed 29.

Only documented assertions are scored. Unknown eligibility and untested
assertions stay PARTIAL; no customer account, photo, or trial is used.
"""
import importlib.util
import argparse
import json
import pathlib
import time
import urllib.request
import uuid
from datetime import datetime, timezone

ROOT=pathlib.Path(__file__).resolve().parents[2]
spec=importlib.util.spec_from_file_location('ev',pathlib.Path(__file__).with_name('run.py'))
ev=importlib.util.module_from_spec(spec);spec.loader.exec_module(ev)
m=ev.live
OUT=ROOT/'target/storefront-eval-20261101/extra-live'/datetime.now().strftime('%Y%m%d-%H%M%S')


def main():
    parser=argparse.ArgumentParser();parser.add_argument('--cases',nargs='+',choices=['ENTRY-01','SEARCH-01','COLOR-05','COLOR-06','COLOR-07'],default=['SEARCH-01','COLOR-07']);parser.add_argument('--color-top',action='store_true',help='Use an explicit TOP variant; preserve it as separate supporting evidence');args=parser.parse_args()
    OUT.mkdir(parents=True,exist_ok=True)
    with urllib.request.urlopen('http://127.0.0.1:8092/actuator/health',timeout=5) as response:
        if json.load(response).get('status')!='UP':raise RuntimeError('Storefront health is not UP; no cases were submitted')
    report={'startedAt':datetime.now(timezone.utc).isoformat(),
            'runtime':json.loads((ROOT/'target/runtime/preview-8092.metadata.json').read_text('utf-8-sig')),
            'cases':[]}
    catalog=ev.freeze_catalog();index=ev.catalog_index(catalog)
    ev.dump(OUT/'catalog.json',catalog)
    for case in args.cases:
        row={'caseId':case+'-TOP' if case=='COLOR-07' and args.color_top else case,'status':'RUNNING','steps':[],'checks':[],'unassessed':[]}
        report['cases'].append(row)
        def save():ev.dump(OUT/'results.json',ev.sanitize(report))
        def step(c,text='',scenario=''):
            rid,reply,elapsed=m.send(c,text_value=text,scenario=scenario)
            row['steps'].append({'requestId':rid,'input':text or '[SCENARIO:'+scenario+']',
                                 'seconds':elapsed,'response':ev.sanitize(reply),
                                 'events':ev.sanitize(m.audit(c,rid))});save();return reply
        def check(name,condition,actual=None):
            row['checks'].append(ev.assertion(name,condition,ev.sanitize(actual)));save()
        try:
            with m.fixtures.test_device() as token:
                c=m.h.Client(token)
                try:
                    c.start();row['journeyId']=c.journey
                    if case=='ENTRY-01':
                        response=step(c,scenario='TOPS')
                        checks,_=ev.grade_items(response,index,category='TOP');row['checks']+=checks
                        row['unassessed'] += [x['actual'] for x in row['checks'] if x['status']=='UNASSESSED']
                    elif case=='SEARCH-01':
                        response=step(c,scenario='BOTTOMS')
                        checks,_=ev.grade_items(response,index,category='BOTTOM');row['checks']+=checks
                        response=step(c,'换一个任务，独立找几件上衣，不用试穿。')
                        checks,_=ev.grade_items(response,index,category='TOP');row['checks']+=checks
                        row['unassessed'] += [x['actual'] for x in row['checks'] if x['status']=='UNASSESSED']
                    elif case in ('COLOR-05','COLOR-06'):
                        prompt=('只找必须是酒红色的上衣，不接受其他颜色替代。' if case=='COLOR-05'
                                else '找上衣，不要酒红色，其他红色系也少推荐，不试穿。')
                        reply=step(c,prompt)
                        checks,products=ev.grade_items(reply,index,category='TOP');row['checks']+=checks
                        row['unassessed'] += [x['actual'] for x in checks if x['status']=='UNASSESSED']
                        if case=='COLOR-05' and products:
                            check('严格酒红结果主色不放宽',all(p.get('color_primary') in ('BURGUNDY','WINE_RED') for p in products),[p.get('color_primary') for p in products])
                        if case=='COLOR-06' and products:
                            def contains_wine(p):
                                colors=[p.get('color_primary')]
                                for key in ('color_secondary_json','accent_colors_json'):
                                    value=p.get(key) or [];colors+=json.loads(value) if isinstance(value,str) else value
                                return bool({'BURGUNDY','WINE_RED','MAROON'} & set(colors))
                            check('明确排除酒红色',all(not contains_wine(p) for p in products),[p.get('color_primary') for p in products])
                            row['unassessed'].append('同色系降权幅度尚需独立对照，单次结果不能证明排序稳定。')
                        if not products:row['unassessed'].append('未找到商品；缺少独立可满足性真值，不能判断应否有结果。')
                    else:
                        reply=step(c,'我想要一点点红的上衣。' if args.color_top else '我想要一点点红的衣服。')
                        body=(reply.get('reply') or reply);text=body.get('text','')
                        actions=reply.get('actions') or body.get('actions') or []
                        combined=text+' '.join(str(a.get('label','')) for a in actions)
                        check('歧义未直接交付颜色结果',not m.h.attachments(reply),text)
                        # Distinct meanings must be visible. A generic clarification
                        # is evidence of caution, but not a fully assessed answer.
                        light=any(s in combined for s in ('浅红','淡红','浅色','浅一点','偏浅'))
                        accent=any(s in combined for s in ('点缀','图案','少量红','一点红','部分红'))
                        if light and accent:check('明确区分浅红与红色点缀',True,combined)
                        else:row['unassessed'].append('未独立确认追问同时说明浅红与红色点缀两种含义。')
                        if not m.h.attachments(reply):
                            second=step(c,'我是说衣服上只有少量红色点缀。')
                            if not args.color_top and not m.h.attachments(second):
                                # Answer the missing category without restating the
                                # colour, so context retention is actually exercised.
                                second=step(c,'找上衣。')
                            checks,products=ev.grade_items(second,index);row['checks']+=checks
                            row['unassessed'] += [x['actual'] for x in checks if x['status']=='UNASSESSED']
                            if products:
                                # Catalog annotations are not pixel evidence and
                                # do not establish the area of red decoration.
                                row['unassessed'].append('已返回商品；点缀面积和实际图案需独立视觉或人工真值。')
                    row['status']=ev.status(row)
                finally:
                    try:c.close()
                    except Exception:pass
        except Exception as error:row.update(status='ERROR_EXECUTION',error=ev.sanitize(str(error))[:1000])
        save();print(case+': '+row['status'],flush=True)
    report['finishedAt']=datetime.now(timezone.utc).isoformat();ev.dump(OUT/'results.json',ev.sanitize(report))


if __name__=='__main__':main()
