"""Real local engine, synthetic audio and mutations. Does not measure human/microphone accuracy."""
from pathlib import Path
import base64, importlib.util, io, json, re, shutil, subprocess, time, wave
import numpy as np

ROOT=Path(__file__).resolve().parents[1]
OUT=ROOT/'target/speech-audio-tests'
CASES=[
 ('khaki','帮我找一条卡其色的宽松长裤，不要牛仔裤。',['卡其','不要']),
 ('stripes','保留照片里的黑白条纹上衣，搭配一条灰色裤子。',['黑白','条纹','灰色']),
 ('reds','我想要酒红色，不要大红色，也不要粉色。',['酒红','不要','粉色']),
 ('pastels','樱花粉、藏蓝色、墨绿色，这几个颜色都可以。',['樱花粉','藏蓝','墨绿']),
 ('anchor','给刚才选中的牛仔上衣搭配裤子。',['牛仔','上衣','裤子']),
 ('standalone','单独挑一件白色衬衫，不用搭照片里的衣服。',['单独','白色','衬衫','不用']),
 ('keep','只换下装，上衣和人物照片都保留。',['下装','上衣','保留']),
 ('negation','这件上衣不要太紧，也不要太厚，适合秋天穿。',['不要','太紧','太厚','秋天']),
 ('tryon','试穿刚才那套，用我已经上传的全身照。',['试穿','全身照']),
 ('charcoal','不是黑色，是深灰色，接近炭灰色。',['不是','黑色','深灰','炭灰']),
 ('warm','红色、黄色、橙色和棕色，都可以试一试。',['红色','黄色','橙色','棕色']),
 ('cool','蓝色、青色、绿色和紫色，都想看看。',['蓝色','青色','绿色','紫色']),
 ('neutrals','白色、黑色、灰色、米白色和奶白色。',['白色','黑色','灰色','米白','奶白']),
 ('pinks','浅粉色、深粉色和玫红色，先看看这些。',['浅粉','深粉','玫红']),
 ('fit','给我找一件宽松的圆领针织上衣，不要印花。',['宽松','圆领','针织','不要','印花']),
 ('reset','这次单独找裤子，不要沿用刚才那件牛仔上衣。',['单独','裤子','不要','牛仔']),
]

def norm(text):return re.sub(r'[^\u4e00-\u9fffA-Za-z0-9]','',text).lower()
def distance(a,b):
 row=list(range(len(b)+1))
 for i,x in enumerate(a,1):
  following=[i]
  for j,y in enumerate(b,1):following.append(min(following[-1]+1,row[j]+1,row[j-1]+(x!=y)))
  row=following
 return row[-1]
def wav(samples):
 b=io.BytesIO()
 with wave.open(b,'wb') as out:out.setnchannels(1);out.setsampwidth(2);out.setframerate(16000);out.writeframes(np.clip(samples,-32768,32767).astype('<i2').tobytes())
 return b.getvalue()
def main():
 OUT.mkdir(parents=True,exist_ok=True)
 casefile=OUT/'cases.json';casefile.write_text(json.dumps([{'id':i,'text':s} for i,s,_ in CASES],ensure_ascii=False),encoding='utf8')
 subprocess.run([shutil.which('pwsh') or 'powershell','-NoProfile','-File',str(ROOT/'scripts/generate-speech-fixtures.ps1'),'-CasesJson',str(casefile),'-OutputDirectory',str(OUT/'wav')],check=True,stdout=subprocess.PIPE,stderr=subprocess.PIPE)
 model=ROOT/'.runtime/speech/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17'
 worker=subprocess.Popen([str(ROOT/'.runtime/speech/venv/Scripts/python.exe'),'-u',str(ROOT/'scripts/offline-speech-worker.py'),'--model-directory',str(model),'--ffmpeg','ffmpeg'],stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.PIPE,text=True,encoding='utf8')
 results=[]
 try:
  assert json.loads(worker.stdout.readline())['ready']
  def decode(data,ident,expected=None,keywords=()):
   worker.stdin.write(json.dumps({'id':ident,'audio':base64.b64encode(data).decode()})+'\n');worker.stdin.flush();r=json.loads(worker.stdout.readline());assert r['id']==ident
   r['case']=ident
   if expected is not None:
    r['expected']=expected;r['errors']=distance(norm(expected),norm(r.get('text','')));r['characters']=len(norm(expected));r['missingKeywords']=[k for k in keywords if norm(k) not in norm(r.get('text',''))]
   results.append(r);return r
  for voice in ['Microsoft_Huihui_Desktop','Microsoft_Kangkang','Microsoft_Yaoyao']:
   for ident,text,keywords in CASES:decode((OUT/'wav'/f'{voice}-{ident}.wav').read_bytes(),voice+':'+ident,text,keywords)
  original=(OUT/'wav/Microsoft_Huihui_Desktop-khaki.wav').read_bytes()
  with wave.open(io.BytesIO(original),'rb') as source:samples=np.frombuffer(source.readframes(source.getnframes()),dtype='<i2').astype(np.float32)
  noisy=samples+np.random.default_rng(71).normal(0,np.sqrt(np.mean(samples*samples))/10**(15/20),len(samples))
  decode(wav(noisy),'noise-15db',CASES[0][1],CASES[0][2])
  with wave.open(io.BytesIO((OUT/'wav/Microsoft_Huihui_Desktop-reset.wav').read_bytes()),'rb') as source:second=np.frombuffer(source.readframes(source.getnframes()),dtype='<i2')
  paused=wav(np.concatenate([samples,np.zeros(8*16000),second]));(OUT/'wav/eight-second-pause.wav').write_bytes(paused)
  decode(paused,'eight-second-pause',CASES[0][1]+CASES[-1][1],['卡其','不要','牛仔'])
  silence=decode(wav(np.zeros(5*16000)),'silence');assert silence.get('text')=='',silence
  malformed=decode(b'not audio','malformed');assert malformed.get('error')=='INVALID_AUDIO',malformed
  longSpeech=decode(wav(np.tile(samples,10)),'continuous-long-speech');assert longSpeech.get('text','').count('不要')>=9,longSpeech
  grace=decode(wav(np.zeros(121*16000)),'browser-final-frame-tolerance');assert grace.get('text')=='' and grace['audioSeconds']==121,grace
  long=decode(wav(np.zeros(123*16000)),'over-duration');assert long.get('error')=='AUDIO_DURATION',long
  oversized=decode(b'x'*(4*1024*1024+1),'over-size');assert oversized.get('error')=='AUDIO_SIZE',oversized
 finally:
  worker.stdin.close();worker.wait(timeout=10)
 measured=[r for r in results if 'characters' in r]
 summary={'syntheticOnly':True,'humanAccuracyMeasured':False,'cloudAudioRequests':0,'cases':len(results),'measuredClips':len(measured),
          'characterErrorRate':sum(r['errors'] for r in measured)/sum(r['characters'] for r in measured),
          'completeKeywordClips':sum(not r['missingKeywords'] for r in measured),'meanElapsedMs':sum(r['elapsedMs'] for r in measured)/len(measured),
          'maxElapsedMs':max(r['elapsedMs'] for r in measured),'results':results}
 (OUT/'results.json').write_text(json.dumps(summary,ensure_ascii=False,indent=2),encoding='utf8')
 print(json.dumps({k:v for k,v in summary.items() if k!='results'}))
 assert summary['characterErrorRate']<.15,'Inspect actual synthetic errors; never silently rewrite customer intent'

if __name__=='__main__':main()
