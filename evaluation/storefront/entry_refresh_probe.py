"""Run the browser refresh probe with a new isolated device."""
import importlib.util
import argparse
import json
import os
import subprocess
from datetime import datetime
from pathlib import Path

here=Path(__file__).resolve().parent
spec=importlib.util.spec_from_file_location('ev',here/'run.py')
ev=importlib.util.module_from_spec(spec);spec.loader.exec_module(ev)
out=ev.ROOT/'target/storefront-eval-20261101/entry-refresh'/datetime.now().strftime('%Y%m%d-%H%M%S')
out.mkdir(parents=True)
runtime=Path(r'C:\Users\14987\.cache\codex-runtimes\codex-primary-runtime\dependencies\node')
parser=argparse.ArgumentParser();parser.add_argument('--api-fixture',action='store_true');args=parser.parse_args()
with ev.live.fixtures.test_device() as token:
    env=dict(os.environ,STOREFRONT_EVAL_TOKEN=token,STOREFRONT_EVAL_OUTPUT=str(out/'results.json'),NODE_PATH=str(runtime/'node_modules'))
    client=None
    if args.api_fixture:
        client=ev.live.h.Client(token);client.start()
        reply=client.message('TOPS');cards=ev.live.h.attachments(reply)
        if not cards:
            ev.dump(out/'results.json',{'cases':[{'caseId':'ENTRY-03','status':'PARTIAL','checks':[],
                      'unassessed':['隔离测试设备的找上衣前置步骤没有返回候选，未执行刷新。'],'fixtureResponse':ev.sanitize(reply)}]})
            client.close();print('PARTIAL report',out,flush=True);raise SystemExit(0)
        selected=client.wait(client.call('/actions/select',{'action':cards[0]['selectionAction']}))
        if not selected.get('accepted'):
            raise RuntimeError('Selection fixture was not accepted')
        env['STOREFRONT_EVAL_COOKIES']=json.dumps([{'name':v.name,'value':v.value,'url':'http://127.0.0.1:8092'} for v in client.jar])
    try:
        proc=subprocess.run([str(runtime/'bin/node.exe'),str(here/'entry_refresh_browser.cjs')],cwd=ev.ROOT,env=env,timeout=420)
    finally:
        if client:
            try:client.close()
            except Exception:pass
    result=out/'results.json'
    if result.exists():
        report=json.loads(result.read_text(encoding='utf-8'))
        report['runtime']=json.loads((ev.ROOT/'target/runtime/preview-8092.metadata.json').read_text(encoding='utf-8-sig'))
        ev.dump(result,ev.sanitize(report))
    print('exit',proc.returncode,'report',out,flush=True)
