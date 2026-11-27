"""Read-only check that localhost serves the tested package and current source assets."""
import hashlib,json,pathlib,time,urllib.request,zipfile
ROOT=pathlib.Path(__file__).resolve().parents[1]
DEST=ROOT/'docs/features/evidence/scenarios-20261015'
def get(path):
    with urllib.request.urlopen('http://127.0.0.1:8092'+path,timeout=4) as response:
        return response.status,response.read(),response.headers.get('Cache-Control','')
if __name__=='__main__':
    until=time.monotonic()+45
    while True:
        try:
            status,body,_=get('/actuator/health')
            if status==200 and json.loads(body)['status']=='UP':break
        except OSError:pass
        if time.monotonic()>until:raise RuntimeError('Local service failed its health check')
        time.sleep(1)
    metadata=json.loads((ROOT/'target/runtime/preview-8092.metadata.json').read_text(encoding='utf-8-sig'))
    jar=pathlib.Path(metadata['RuntimeJar']);assert hashlib.sha256(jar.read_bytes()).hexdigest()==metadata['JarSha256']
    assert hashlib.sha256((ROOT/'target/ykd-summer-0.0.1-SNAPSHOT.jar').read_bytes()).hexdigest()==metadata['JarSha256']
    checks={}
    with zipfile.ZipFile(jar) as archive:
        for path in sorted((ROOT/'src/main/resources/static/storefront').iterdir()):
            if path.suffix not in {'.html','.js','.css'}:continue
            status,data,cache=get('/storefront/'+path.name+'?scenario-verification=20261015')
            checks[path.name]=status==200 and data==path.read_bytes()==archive.read('BOOT-INF/classes/static/storefront/'+path.name) and 'no-store' in cache
        guide=archive.read('BOOT-INF/classes/com/example/ykdsummer/storefront/StorefrontVisualGuideService.class')
        assert all(symbol in guide for symbol in [b'proposalQueryPatch',b'independentEvidence',b'colorCatalog',b'anchorQuestion'])
        ledger=archive.read('BOOT-INF/classes/com/example/ykdsummer/ai/service/AiCostLedger.class')
        assert b'ON DUPLICATE KEY UPDATE scope_id=scope_id' in ledger
    assert all(checks.values())
    report={'health':'UP','pageStatus':get('/storefront/')[0],'pid':metadata['PID'],'runtimeSha256':metadata['JarSha256'],
        'url':metadata['URL'],'assetsSourcePackagedServedEqual':checks,'scenarioFixesPackaged':True,
        'imageFallbackConfigured':metadata['ImageFallbackConfigured']}
    DEST.mkdir(parents=True,exist_ok=True);(DEST/'runtime-verification.json').write_text(json.dumps(report,indent=2),encoding='utf8')
    print(json.dumps(report))
