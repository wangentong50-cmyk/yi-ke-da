"""Real offline-ASR HTTP on locally synthesized speech; never user microphone audio."""
import argparse,hashlib,importlib.util,json,pathlib,re,time,uuid
ROOT=pathlib.Path(__file__).resolve().parents[2]
s=importlib.util.spec_from_file_location('eval',pathlib.Path(__file__).with_name('run.py'));ev=importlib.util.module_from_spec(s);s.loader.exec_module(ev)
OUT=ROOT/'target/storefront-evaluation-business-repair-20261031/voice-fixtures'
CASES=[('outing-pauses.wav','帮我换一套出去出去玩放松一下的穿搭比较鲜亮一点比较有活力',['出去玩','放松','穿搭','鲜亮','活力']),('color-negation.wav','保留我的裤子找浅色上衣不要黑色这次不用试穿',['裤子','浅色','上衣','不要黑色','不用试穿']),('long-pause.wav','不要黑色上衣找灰色或者棕色长裤',['不要黑色','上衣','灰色','或者','棕色','长裤'])]
def normalized(s):return re.sub(r'[^\u4e00-\u9fffA-Za-z0-9]','',s).lower()
def distance(a,b):
    row=list(range(len(b)+1))
    for i,x in enumerate(a,1):
        nxt=[i]
        for j,y in enumerate(b,1):nxt.append(min(nxt[-1]+1,row[j]+1,row[j-1]+(x!=y)))
        row=nxt
    return row[-1]
def main():
    parser=argparse.ArgumentParser();parser.add_argument('--send-scene',action='store_true');args=parser.parse_args()
    if (OUT/'report.json').exists():
        import shutil
        shutil.copyfile(OUT/'report.json',OUT/('prior-'+str(time.time_ns())+'.json'))
    report={'caseId':'VOICE-01','mode':'REAL_HTTP_LOCAL_ASR_SYNTHETIC_AUDIO','permission':'User authorized generating supplemental evaluation fixtures in current task','source':'Local Windows System.Speech Microsoft Huihui Desktop synthesis','usesHumanRecording':False,'microphoneFrontendTested':False,'cloudAudioCalls':0,'cases':[],'status':'RUNNING','runtime':json.loads((ROOT/'target/runtime/preview-8092.metadata.json').read_text('utf-8-sig'))}
    ev.dump(OUT/'report.json',report)
    with ev.live.fixtures.test_device() as token:
        c=ev.live.h.Client(token)
        try:
            c.start();report['journeyId']=c.journey;report['worker']=c.call('/speech/status');before=c.call('/timeline')
            if not report['worker'].get('available'):report.update(status='BLOCKED_ENVIRONMENT',reason='Local ASR unavailable');return
            for filename,reference,terms in CASES:
                data=(OUT/filename).read_bytes();boundary='VoiceEval'+uuid.uuid4().hex
                payload=f'--{boundary}\r\nContent-Disposition: form-data; name="audio"; filename="speech.wav"\r\nContent-Type: audio/wav\r\n\r\n'.encode()+data+f'\r\n--{boundary}--\r\n'.encode()
                start=time.monotonic();reply=c.call('/speech/transcribe',payload,content_type='multipart/form-data; boundary='+boundary);actual=normalized(reply.get('text',''));truth=normalized(reference)
                row={'fixture':filename,'sha256':hashlib.sha256(data).hexdigest(),'expectedVerbatim':reference,'actual':reply.get('text'),'missingIntentTerms':[t for t in terms if t not in actual],'editErrors':distance(truth,actual),'referenceCharacters':len(truth),'seconds':round(time.monotonic()-start,3),'offline':reply.get('offline'),'engine':reply.get('engine'),'punctuationCollisions':len(re.findall(r'[。！？][，。！？]',reply.get('text','')))}
                row['characterErrorRate']=row['editErrors']/max(1,len(truth));report['cases'].append(row);ev.dump(OUT/'report.json',report)
            report['recognitionDidNotAutoSendChat']=c.call('/timeline')==before
            report['syntheticContractPassed']=all(not r['missingIntentTerms'] and not r['punctuationCollisions'] and r['offline'] for r in report['cases']) and report['recognitionDidNotAutoSendChat']
            if args.send_scene:
                text=report['cases'][0]['actual'];rid,reply,elapsed=ev.live.send(c,text_value=text,request_id=str(uuid.uuid4()))
                attachments=(reply.get('reply') or reply).get('attachments',[])
                report['explicitUserSendSimulation']={'requestId':rid,'input':text,'seconds':elapsed,'text':ev.live.text(reply),'selectableResults':len([a for a in attachments if a.get('selectionAction')]),'decisions':ev.sanitize(ev.collect_decisions(c,rid))}
                report['sceneResultDelivered']=bool(attachments)
            report['status']='PARTIAL' # Synthetic service coverage cannot prove actual microphone / human voice quality.
        except Exception as error:report.update(status='ERROR_EXECUTION',error=ev.sanitize(str(error)))
        finally:
            c.close();ev.dump(OUT/'report.json',report)
    print(json.dumps({'status':report['status'],'syntheticContractPassed':report.get('syntheticContractPassed'),'clips':len(report['cases'])}))
if __name__=='__main__':main()
