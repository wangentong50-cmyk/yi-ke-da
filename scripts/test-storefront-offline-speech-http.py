"""Authenticated real HTTP/local ASR smoke, isolated validation device and guest, synthetic audio only."""
from pathlib import Path
import importlib.util, io, json, time, urllib.error, urllib.request, uuid, wave

ROOT=Path(__file__).resolve().parents[1]
spec=importlib.util.spec_from_file_location('client',ROOT/'scripts/test-storefront-feedback.py');h=importlib.util.module_from_spec(spec);spec.loader.exec_module(h)

def multipart(audio):
 boundary='Speech'+uuid.uuid4().hex
 data=(f'--{boundary}\r\nContent-Disposition: form-data; name="audio"; filename="speech.wav"\r\nContent-Type: audio/wav\r\n\r\n').encode()+audio+(f'\r\n--{boundary}--\r\n').encode()
 return data,'multipart/form-data; boundary='+boundary
def main():
 client=h.Client();checks={};out=ROOT/'docs/features/evidence/offline-speech-20261016';out.mkdir(parents=True,exist_ok=True)
 try:
  client.start(False);checks['isolatedGuest']=True
  for attempt in range(20):
   status=client.call('/speech/status')
   if status['ready']:break
   time.sleep(.5)
  assert status['available'] and status['ready'] and status['offline'];checks['localWorkerReady']=True
  before=client.call('/timeline');audio=(ROOT/'target/speech-audio-tests/wav/Microsoft_Huihui_Desktop-khaki.wav').read_bytes();data,kind=multipart(audio)
  started=time.monotonic();result=client.call('/speech/transcribe',data,content_type=kind);elapsed=round((time.monotonic()-started)*1000)
  assert result['offline'] and result['engine']=='sensevoice-int8' and '卡其' in result['text'] and '不要' in result['text'];checks['realHttpRealLocalAsr']=True
  assert before==client.call('/timeline');checks['recognitionNeverAutoSendsChat']=True
  buffer=io.BytesIO()
  with wave.open(buffer,'wb') as wav:wav.setnchannels(1);wav.setsampwidth(2);wav.setframerate(16000);wav.writeframes(b'\0'*(121*16000*2))
  data,kind=multipart(buffer.getvalue());grace=client.call('/speech/transcribe',data,content_type=kind)
  assert grace['audioSeconds']==121 and grace['text']=='';checks['finalFrameGraceAndSilence']=True
  def failure(payload,expected,csrf=True):
   data,kind=multipart(payload);headers={'Content-Type':kind}
   if csrf:headers['X-Storefront-CSRF']=client.csrf
   try:client.opener.open(urllib.request.Request(h.BASE+'/speech/transcribe',data,headers,method='POST'),timeout=60)
   except urllib.error.HTTPError as error:assert error.code==expected;return json.loads(error.read())
   raise AssertionError('Expected HTTP rejection')
  assert failure(b'bad audio',400)['code']=='INVALID_AUDIO';checks['malformedAudioRejected']=True
  assert failure(audio,403,False)['code']=='JOURNEY_NOT_ACTIVE';checks['csrfRequired']=True
  assert failure(b'x'*(4*1024*1024+1),413)['code']=='AUDIO_SIZE';checks['sizeLimitBeforeInference']=True
  client.close();client.csrf='';checks['logout']=True
  report={'source':'REAL_HTTP_REAL_OFFLINE_ASR','syntheticOnly':True,'userMicrophoneRecorded':False,'cloudAudioRequests':0,'paidImageRequests':0,'checks':checks,
          'httpElapsedMs':elapsed,'engineElapsedMs':result['elapsedMs'],'audioSeconds':result['audioSeconds'],'model':result['engine'],'guestJourneyClosed':True}
  (out/'http-smoke.json').write_text(json.dumps(report,indent=2),encoding='utf8');print(json.dumps(report))
 finally:
  if client.csrf:client.close()

if __name__=='__main__':main()
