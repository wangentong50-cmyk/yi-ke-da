"""Restart test for one disposable terminal/member; never affects customer credentials."""
import importlib.util
import json
import pathlib
import subprocess
import time
import urllib.request
from datetime import datetime, timezone

HERE=pathlib.Path(__file__).resolve().parent
spec=importlib.util.spec_from_file_location('ev',HERE/'run.py')
ev=importlib.util.module_from_spec(spec);spec.loader.exec_module(ev)
m=ev.live;root=ev.ROOT
out=root/'target/storefront-eval-20261101/device-restart'/datetime.now().strftime('%Y%m%d-%H%M%S')
out.mkdir(parents=True)
report={'caseId':'ENTRY-05','startedAt':datetime.now(timezone.utc).isoformat(),'status':'RUNNING','checks':{},'unassessed':[]}
def save():ev.dump(out/'results.json',ev.sanitize({'cases':[report]}))
def idle():
    with m.fixtures.database_module.database() as db,db.cursor() as cursor:
        cursor.execute("SELECT COUNT(*) n FROM storefront_web_request WHERE status IN ('RUNNING','QUEUED')"); requests=cursor.fetchone()['n']
        cursor.execute("SELECT COUNT(*) n FROM image_channel_jobs WHERE state IN ('QUEUED','RUNNING') AND updated_at>NOW()-INTERVAL 10 MINUTE"); jobs=cursor.fetchone()['n']
        return requests==0 and jobs==0
try:
    with m.fixtures.test_device() as token:
        c=m.h.Client(token)
        try:
            c.start(member=True)
            rid,reply,_=m.send(c,text_value='以后不要推荐黑色上衣。')
            before_prefs=c.call('/preferences')['preferences'];before_device=c.call('/device');before_journey=c.journey
            assert any(p.get('scopeCode')=='TOP' and p.get('valueCode')=='BLACK' for p in before_prefs),'Preference fixture not saved'
            report['checks']['fixturePreferenceSaved']=True;save()
            if not idle():
                report.update(status='PARTIAL',reason='检测到进行中的门店请求或图片任务，未重启');save();raise SystemExit(0)
            with (out/'restart-output.log').open('w',encoding='utf-8') as log:
                r=subprocess.run(['pwsh','-NoProfile','-File','scripts/start-showcase.ps1','-Restart'],cwd=root,stdout=log,stderr=subprocess.STDOUT,timeout=45)
            assert r.returncode==0,'Restart script failed; see restart-output.log'
            deadline=time.monotonic()+90
            while time.monotonic()<deadline:
                try:
                    with urllib.request.urlopen('http://127.0.0.1:8092/actuator/health',timeout=3) as response:
                        if json.load(response).get('status')=='UP':break
                except Exception:pass
                time.sleep(2)
            else:raise RuntimeError('Service did not become healthy')
            after_device=c.call('/device');session=c.call('/session');after_prefs=c.call('/preferences')['preferences']
            report['checks']['deviceStillActivated']=bool(before_device.get('active') and after_device.get('active'))
            report['checks']['sameDeviceId']=bool(before_device.get('deviceCode') and before_device.get('deviceCode')==after_device.get('deviceCode'))
            report['checks']['sameJourney']=session.get('journeyId')==before_journey
            report['checks']['preferencesPersist']=before_prefs==after_prefs
            report['deviceFields']=sorted(after_device.keys())
            if not before_device.get('deviceCode'):report['unassessed'].append('设备API未提供可比较的deviceCode。')
            failures=[k for k,v in report['checks'].items() if v is False and not (k=='sameDeviceId' and not before_device.get('deviceCode'))]
            report['status']='FAIL' if failures else 'PARTIAL' if report['unassessed'] else 'PASS'
            report['runtime']=json.loads((root/'target/runtime/preview-8092.metadata.json').read_text(encoding='utf-8-sig'))
        finally:
            try:c.close()
            except Exception:pass
except Exception as exc:
    report.update(status='ERROR_EXECUTION',error=ev.sanitize(str(exc))[:1000])
finally:
    report['finishedAt']=datetime.now(timezone.utc).isoformat();save();print(report['status'],report.get('checks'),str(out),flush=True)
