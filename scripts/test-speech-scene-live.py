"""Authenticated local speech verification on a fresh terminal; never automatically sends recognized text."""
import importlib.util,json,pathlib,time,uuid,urllib.request
ROOT=pathlib.Path(__file__).resolve().parents[1]
def module(name,file):
 spec=importlib.util.spec_from_file_location(name,ROOT/'scripts'/file);m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m);return m
h=module('speech_http','test-storefront-feedback.py');fixtures=module('speech_devices','showcase-test-fixtures.py')
def main():
 until=time.monotonic()+45
 while True:
  try:
   with urllib.request.urlopen('http://127.0.0.1:8092/actuator/health',timeout=3) as response:
    if json.load(response).get('status')=='UP':break
  except Exception:
   if time.monotonic()>=until:raise
  time.sleep(.5)
 with fixtures.test_device() as token:
  c=h.Client(token);report={}
  try:
   c.start();report['journey']=c.journey
   status=c.call('/speech/status');assert status['available'] and status['ready'] and status['offline'],status
   before=c.call('/timeline');results=[]
   for name in ['Microsoft_Huihui_Desktop-khaki.wav','eight-second-pause.wav']:
    audio=(ROOT/'target/speech-audio-tests/wav'/name).read_bytes();boundary='Speech'+uuid.uuid4().hex
    data=f'--{boundary}\r\nContent-Disposition: form-data; name="audio"; filename="synthetic.wav"\r\nContent-Type: audio/wav\r\n\r\n'.encode()+audio+f'\r\n--{boundary}--\r\n'.encode()
    r=c.call('/speech/transcribe',data,content_type='multipart/form-data; boundary='+boundary)
    assert r['offline'] and '卡其' in r['text'] and '不要' in r['text'] and '。，' not in r['text'],r
    results.append({'fixture':name,**r})
   assert before==c.call('/timeline'),'Speech recognition unexpectedly sent a customer message'
   report.update(passed=True,source='REAL_HTTP_REAL_LOCAL_ASR_SYNTHETIC_AUDIO',cloudAudioRequests=0,automaticChatMessages=0,results=results)
  finally:c.close()
 (ROOT/'target/speech-scene-http-report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8');print(json.dumps(report,ensure_ascii=False))
if __name__=='__main__':main()
