"""No-model HTTP smoke of the current local preview; isolated guest and explicit logout."""
import importlib.util,json,pathlib,urllib.request,urllib.error,datetime
root=pathlib.Path(__file__).resolve().parents[1]
spec=importlib.util.spec_from_file_location('client',root/'scripts/test-storefront-feedback.py');h=importlib.util.module_from_spec(spec);spec.loader.exec_module(h)
client=h.Client();checks={}
try:
 with urllib.request.urlopen('http://127.0.0.1:8092/storefront/',timeout=10) as response:
  checks['storefrontPage']=response.status==200
 client.start(False);checks['guestJourneyCreated']=bool(client.journey)
 for endpoint in ['session','recommendation-context','outfit-history']:
  client.call('/'+endpoint);checks[endpoint]=True
 try:
  client.opener.open(h.BASE+'/preferences',timeout=10)
  raise AssertionError('Guest cannot read member-only preferences')
 except urllib.error.HTTPError as error:
  assert error.code==403 and json.loads(error.read())['code']=='MEMBER_REQUIRED'
  checks['memberPreferenceBoundary']=True
 client.close();client.csrf='';checks['logout']=True
 result={'source':'REAL_HTTP','scope':'NO_MODEL_GUEST_READ_LOGOUT','observedAt':datetime.datetime.now(datetime.timezone.utc).isoformat(),'modelRequests':0,'checks':checks,
         'note':'Does not validate paid recommendation, image generation, TLS, capacity or human quality.'}
 (root/'target/production-preview-smoke-20261005.json').write_text(json.dumps(result,ensure_ascii=False,indent=2),encoding='utf-8')
 print(json.dumps({'checksPassed':len(checks),'modelRequests':0}))
finally:
 if client.csrf:client.close()
