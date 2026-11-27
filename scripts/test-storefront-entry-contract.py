"""Feed actual HTTP session views into the shipped frontend timer; isolated guest only."""
import importlib.util, json, pathlib, subprocess, sys, urllib.request
ROOT=pathlib.Path(__file__).resolve().parents[1]
sys.stdout.reconfigure(encoding='utf-8')
def module(name,file):
    spec=importlib.util.spec_from_file_location(name,ROOT/'scripts'/file)
    m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m);return m
h=module('entry_http','test-storefront-feedback.py')
f=module('entry_fixture','showcase-test-fixtures.py')
report={'checks':{},'runtime':json.loads((ROOT/'target/runtime/preview-8092.metadata.json').read_text(encoding='utf-8-sig'))['JarSha256']}
try:
    with f.test_device() as token:
        c=h.Client(token)
        try:
            c.call('/device/activate',{'activationToken':token})
            started=c.call('/sessions/guest',{});c.set_session(started)
            read=c.call('/session')
            renewed=c.call('/sessions/activity',{'journeyId':c.journey,'processing':False})
            views=[]
            for value in [started,read,renewed]:
                assert value['authenticated'] and value['journeyId']==c.journey and value['journeyExpiresAt']
                views.append({k:value[k] for k in ['authenticated','journeyId','journeyExpiresAt']})
            script=(ROOT/'src/main/resources/static/storefront/storefront-session.js').read_text(encoding='utf-8')
            served=urllib.request.urlopen('http://127.0.0.1:8092/storefront/storefront-session.js',timeout=10).read().decode('utf-8')
            assert served==script,'Running jar does not contain the verified frontend module'
            fixture=ROOT/'target/storefront-entry-contract-views.json'
            fixture.write_text(json.dumps(views),encoding='utf-8')
            code="""
const assert=require('node:assert/strict'),fs=require('node:fs');
const {create}=require('./src/main/resources/static/storefront/storefront-session.js');
const views=JSON.parse(fs.readFileSync('target/storefront-entry-contract-views.json','utf8'));
(async()=>{
 let now=Date.parse(views[0].journeyExpiresAt)-45000;
 const expired=[],warnings=[],updates=[];
 const engine=create({now:()=>now,read:async()=>views[1],renew:async()=>views[2],
 onExpire:r=>expired.push(r),onWarning:s=>warnings.push(s),onUpdate:v=>updates.push(v)});
 engine.start(views[0]);await engine.tick();assert.equal(warnings.at(-1),45);
 for(let i=0;i<4;i++){now+=5000;await engine.tick();}
 assert.equal(warnings.at(-1),25);assert.deepEqual(expired,[]);
 await engine.touch();assert.equal(updates.at(-1).journeyExpiresAt,views[2].journeyExpiresAt);
 await engine.confirm();assert.deepEqual(expired,[]);console.log('REAL_SESSION_VIEW_FRONTEND=PASS');
})().catch(e=>{console.error(e);process.exitCode=1});
"""
            result=subprocess.run([r'D:\Nodejs\node.exe','-e',code],cwd=ROOT,capture_output=True,text=True)
            assert result.returncode==0,result.stdout+result.stderr
            report['checks']={'actual_guest_read_renewal_contract':True,'shipped_module_matches_source':True,'real_views_frontend_twenty_seconds_and_renewal':True}
            report['views']=views;report['status']='PASS';print(result.stdout.strip())
        finally:c.close()
except BaseException as e:
    report['status']='FAILED';report['failure']=str(e);raise
finally:
    (ROOT/'target/storefront-entry-contract-report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8')
