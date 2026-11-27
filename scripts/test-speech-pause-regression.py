"""Compare frozen/current local ASR on identical synthetic Mandarin with hesitations. No customer audio."""
from pathlib import Path
import gc,importlib.util,json,re,shutil,subprocess,sys,time,wave,zipfile
import numpy as np

ROOT=Path(__file__).resolve().parents[1]
OUT=ROOT/'target/speech-pause-regression-20261024'
PHRASES={
 'outing':['我想要一套','出去玩','放松一下的','比较欢快一点','比较鲜亮一点','比较有活力的穿搭'],
 'colors':['找一件','酒红色的上衣','不要黑色','裤子灰色或者棕色都可以'],
 'jeans':['帮我找一条','牛仔长裤','不要短裤'],
 'hesitation':['我想','就是那个','出去','出去玩放松一下','比较鲜亮有活力的穿搭'],
 'alternatives':['上衣白色或者蓝色','裤子灰色或者棕色','不要黑色']}
VOICES=['Microsoft_Huihui_Desktop','Microsoft_Kangkang','Microsoft_Yaoyao']

def norm(text):return re.sub(r'[^\u4e00-\u9fffA-Za-z0-9]','',text).lower()
def errors(a,b):
 row=list(range(len(b)+1))
 for i,x in enumerate(a,1):
  next=[i]
  for j,y in enumerate(b,1):next.append(min(next[-1]+1,row[j]+1,row[j-1]+(x!=y)))
  row=next
 return row[-1]
def read(file):
 with wave.open(str(file),'rb') as w:
  assert w.getframerate()==16000 and w.getnchannels()==1
  return np.frombuffer(w.readframes(w.getnframes()),dtype='<i2').astype(np.float32)/32768
def module(name,file):
 spec=importlib.util.spec_from_file_location(name,file);m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m);return m
def main():
 OUT.mkdir(parents=True,exist_ok=True)
 phrases=[{'id':f'{key}-{i}','text':phrase} for key,parts in PHRASES.items() for i,phrase in enumerate(parts)]
 source=OUT/'phrases.json';source.write_text(json.dumps(phrases,ensure_ascii=False),encoding='utf-8')
 subprocess.run([shutil.which('pwsh') or 'powershell','-NoProfile','-File',str(ROOT/'scripts/generate-speech-fixtures.ps1'),'-CasesJson',str(source),'-OutputDirectory',str(OUT/'wav')],check=True,capture_output=True)
 cases=[]
 for voice in VOICES:
  for key,phrases in PHRASES.items():
   parts=[]
   for i in range(len(phrases)):
    if i:parts.append(np.zeros(int(16000*(.7 if i%2 else 1.1)),dtype=np.float32))
    parts.append(read(OUT/'wav'/f'{voice}-{key}-{i}.wav'))
   samples=np.concatenate(parts);expected=''.join(phrases)
   cases.append((voice+':'+key,expected,samples))
   if key in ['colors','outing']:
    noise=np.random.default_rng(20261024).normal(0,np.sqrt(np.mean(samples*samples))/10**(15/20),len(samples)).astype(np.float32)
    cases.append((voice+':'+key+':noise15db',expected,samples+noise))
  cases.append((voice+':long-pause',PHRASES['colors'][2]+PHRASES['alternatives'][0],np.concatenate([read(OUT/'wav'/f'{voice}-colors-2.wav'),np.zeros(8*16000),read(OUT/'wav'/f'{voice}-alternatives-0.wav')])))
 with zipfile.ZipFile(ROOT/'target/speech-scene-baseline-20261024.zip') as z:(OUT/'baseline-worker.py').write_bytes(z.read('scripts/offline-speech-worker.py'))
 model=ROOT/'.runtime/speech/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17'
 report={'syntheticOnly':True,'humanAccuracyMeasured':False,'cloudAudioRequests':0,'sameAudioForBothVersions':True,'summary':{}}
 for label,file in [('baseline',OUT/'baseline-worker.py'),('current',ROOT/'scripts/offline-speech-worker.py')]:
  engine=module('pause_'+label,file).Engine(model);records=[]
  for index,(name,expected,samples) in enumerate(cases):
   started=time.monotonic();text=engine.transcribe(samples)
   row={'case':name,'expected':expected,'text':text,'characters':len(norm(expected)),'errors':errors(norm(expected),norm(text)),
    'elapsedMs':round((time.monotonic()-started)*1000),'punctuationCollisions':len(re.findall(r'[。！？][，。！？]',text)),
    'diagnostics':getattr(engine,'last_diagnostics',{})}
   records.append(row);print(label,name,row['errors'],row['punctuationCollisions'],flush=True)
  report[label]=records
  report['summary'][label]={'clips':len(records),'characterErrorRate':sum(r['errors'] for r in records)/sum(r['characters'] for r in records),
   'punctuationCollisions':sum(r['punctuationCollisions'] for r in records),'meanElapsedMs':sum(r['elapsedMs'] for r in records)/len(records)}
  del engine;gc.collect()
 (OUT/'report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8')
 print(json.dumps(report['summary'],ensure_ascii=False),flush=True)
 assert report['summary']['current']['punctuationCollisions']==0
 assert report['summary']['current']['characterErrorRate']<=report['summary']['baseline']['characterErrorRate']+.02,'Word errors regressed; inspect same-audio evidence'
if __name__=='__main__':main()
