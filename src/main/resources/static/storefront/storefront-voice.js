(function(root){
 'use strict';
 const LIMIT_SECONDS=120,LIMIT_BYTES=4*1024*1024;
 function cleanPunctuation(text){
  return (text||'').trim().replace(/[，。！？；：、,.!?;:]{2,}/g,marks=>/[?？]/.test(marks)?'？':/[!！]/.test(marks)?'！':marks.at(-1));
 }
 function joinFragments(parts){
  const values=parts.map(cleanPunctuation).filter(Boolean);let result='';
  for(let i=0;i<values.length;i++){
   const value=i<values.length-1?values[i].replace(/[，。；：,.;:]+$/,''):values[i];
   result+=(/[A-Za-z0-9]$/.test(result)&&/^[A-Za-z0-9]/.test(value)?' ':'')+value;
  }
  return cleanPunctuation(result);
 }
 function append(input,text){
  text=cleanPunctuation(text);if(!text)return;
  const before=input.value;input.value=before?before+(/[，。！？；：、,.!?;:\s]$/.test(before)?'':'，')+text:text;
  input.dispatchEvent?.(new Event('input',{bubbles:true}));
 }
 function mount({button,input,status,cancel,owner,busy,getStatus,transcribe,notice=()=>{},onChange=()=>{},
                 mediaDevices=root.navigator?.mediaDevices,Recorder=root.MediaRecorder,
                 Recognition=root.SpeechRecognition||root.webkitSpeechRecognition,now=()=>Date.now()}){
  let state='idle',epoch=0,scope='',stream=null,recorder=null,recognizer=null,timer=null,restartTimer=null,statusTimer=null;
  let started=0,chunks=[],bytes=0,cached=null,request=null,interim='',restartFailures=0,browserMode=false;
  let browserParts=[],browserFinals=new Map();
  const active=()=>['starting','listening','transcribing'].includes(state);
  function render(text=''){
   button.textContent=state==='listening'?'■':state==='transcribing'?'…':'🎙';
   const label=state==='listening'?'结束语音输入':state==='transcribing'?'正在转写语音':state==='error'&&cached?'重试语音识别':'语音输入';
   button.setAttribute('aria-label',label);button.setAttribute('aria-pressed',String(state==='listening'));button.title=label;
   status.textContent=text;status.parentElement.hidden=!text;cancel.hidden=!active()&&state!=='error';onChange(active());
  }
  function clearTimer(){if(timer!==null)root.clearInterval(timer);timer=null;if(restartTimer!==null)root.clearTimeout(restartTimer);restartTimer=null;if(statusTimer!==null)root.clearTimeout(statusTimer);statusTimer=null;}
  function completed(){
   clearTimer();state='idle';render('已转成文字，请确认后发送');
   const token=epoch;statusTimer=root.setTimeout(()=>{statusTimer=null;if(valid(token)&&state==='idle')render();},1400);
  }
  function tracks(){for(const track of stream?.getTracks()||[])track.stop();stream=null;}
  function valid(token){return token===epoch&&scope===owner();}
  function reset(){
   epoch++;clearTimer();request?.abort();request=null;
   const previous=recorder;recorder=null;recognizer?.abort();recognizer=null;
   if(previous&&previous.state!=='inactive')try{previous.stop();}catch(_){}
   tracks();chunks=[];bytes=0;cached=null;interim='';browserParts=[];browserFinals.clear();state='idle';render();
  }
  function tick(){
   const seconds=Math.floor((now()-started)/1000);
   if(seconds>=LIMIT_SECONDS){notice('已录满2分钟，正在转成文字；还可以继续补充');void stop();return;}
   render(`正在听 · ${Math.floor(seconds/60)}:${String(seconds%60).padStart(2,'0')} / 2:00 · 点麦克风结束${browserMode&&interim?' · '+interim.slice(-45):''}`);
  }
  function fail(message,token){if(!valid(token))return;clearTimer();tracks();state='error';render(message);}
  async function convert(token){
   if(!valid(token)||!cached)return;
   state='transcribing';request=new AbortController();render('正在本机转成文字…');
   try{
    const value=await transcribe(cached,request.signal);
    if(!valid(token))return;
    if(!value?.text?.trim()){cached=null;state='idle';render();notice('没有听清，请靠近麦克风再录一次');return;}
    append(input,value.text);cached=null;completed();
   }catch(error){if(valid(token)&&error.name!=='AbortError')fail(error.message||'识别暂未完成，点麦克风重试；也可以取消重录',token);}
   finally{if(valid(token))request=null;}
  }
  function finishRecording(token){
   if(!valid(token)||!recorder)return;tracks();recorder=null;
   cached=new Blob(chunks,{type:chunks[0]?.type||'audio/webm'});chunks=[];bytes=0;
   if(!cached.size){cached=null;fail('没有录到声音，请检查麦克风后重试',token);return;}
   void convert(token);
  }
  function commitBrowserCycle(){
   browserParts.push(...Array.from(browserFinals.entries()).sort((a,b)=>a[0]-b[0]).map(([,text])=>text));
   if(interim)browserParts.push(interim);browserFinals.clear();interim='';
  }
  function flushBrowserText(){
   commitBrowserCycle();append(input,joinFragments(browserParts));browserParts=[];
  }
  function finishBrowser(){
   flushBrowserText();
   clearTimer();epoch++;recognizer=null;completed();
  }
  async function stop(){
   if(state!=='listening')return;
   clearTimer();
   if(browserMode){state='transcribing';render('正在收尾…');recognizer?.stop();const token=epoch;
    restartTimer=root.setTimeout(()=>{if(valid(token)&&state==='transcribing')finishBrowser();},1500);return;}
   state='transcribing';render('正在本机转成文字…');
   try{recorder.stop();}catch(_){finishRecording(epoch);}
  }
  function startBrowser(token){
   if(!Recognition){fail('当前设备暂不支持语音输入，请先使用文字',token);return;}
   browserMode=true;state='listening';started=now();restartFailures=0;
   const recognition=new Recognition();recognizer=recognition;
   recognition.lang='zh-CN';recognition.continuous=true;recognition.interimResults=true;recognition.maxAlternatives=3;
   recognition.onresult=event=>{
    if(!valid(token))return;interim='';restartFailures=0;
    for(let i=0;i<event.results.length;i++){
     const result=event.results[i],text=result[0]?.transcript||'';
     if(result.isFinal)browserFinals.set(i,text);
     else interim+=text;
    }
    if(state==='listening')tick();
   };
   recognition.onerror=event=>{
    if(!valid(token))return;
    if(['not-allowed','service-not-allowed','audio-capture'].includes(event.error)){
     flushBrowserText();state='error';clearTimer();recognizer=null;
     render(event.error==='audio-capture'?'没有找到可用麦克风':'请在浏览器中允许使用麦克风');
    }else if(!['no-speech','aborted'].includes(event.error)&&++restartFailures>3){
     flushBrowserText();fail('浏览器语音暂不可用，已保留文字，请稍后重试',token);
    }
   };
   recognition.onend=()=>{
    if(!valid(token))return;
    if(state==='transcribing'){finishBrowser();return;}
    if(state!=='listening')return;
    commitBrowserCycle();
    restartTimer=root.setTimeout(()=>{if(valid(token)&&state==='listening')try{recognition.start();}catch(_){fail('语音暂未连接，请重试',token);}},350);
   };
   try{recognition.start();timer=root.setInterval(tick,1000);tick();}
   catch(_){fail('请在浏览器中允许使用麦克风',token);}
  }
  async function start(){
   if(busy()||!owner()){notice('请先完成当前操作');return;}
   if(state==='error'&&cached){await convert(epoch);return;}
   reset();const token=epoch;scope=owner();state='starting';render('正在连接麦克风…');
   try{
    const capability=await getStatus();if(!valid(token))return;
    if(!capability.available){startBrowser(token);return;}
    if(!mediaDevices?.getUserMedia||!Recorder){fail('当前设备无法录音，请检查浏览器和麦克风',token);return;}
    const acquired=await mediaDevices.getUserMedia({audio:{echoCancellation:true,noiseSuppression:true,autoGainControl:true}});
    if(!valid(token)){for(const track of acquired.getTracks())track.stop();return;}
    stream=acquired;browserMode=false;chunks=[];bytes=0;
    const mime=['audio/webm;codecs=opus','audio/ogg;codecs=opus','audio/mp4'].find(type=>Recorder.isTypeSupported?.(type));
    recorder=new Recorder(stream,mime?{mimeType:mime}:undefined);
    recorder.ondataavailable=event=>{if(!valid(token)||!event.data?.size)return;chunks.push(event.data);bytes+=event.data.size;
     if(bytes>LIMIT_BYTES){reset();notice('录音太长，请分两次说');}};
    recorder.onstop=()=>finishRecording(token);
    recorder.onerror=()=>{if(valid(token)){try{recorder.stop();}catch(_){finishRecording(token);}}};
    for(const track of stream.getTracks())track.addEventListener?.('ended',()=>{if(valid(token)&&state==='listening'){notice('麦克风已断开，正在保留已录内容');void stop();}});
    recorder.start(500);started=now();state='listening';timer=root.setInterval(tick,1000);tick();
   }catch(error){if(valid(token))fail(['NotAllowedError','SecurityError'].includes(error.name)?'请在浏览器中允许使用麦克风':error.message||'麦克风未连接，请重试',token);}
  }
  button.onclick=()=>{if(state==='starting'){reset();return;}if(state==='listening'){void stop();return;}if(state==='transcribing')return;void start();};
  cancel.onclick=reset;
  function hide(){if(root.document?.hidden&&state==='listening')void stop();}
  function editing(){if(state==='idle'&&statusTimer!==null){clearTimer();render();}}
  input.addEventListener?.('input',editing);
  root.document?.addEventListener('visibilitychange',hide);
  render();return {active,reset,stop,state:()=>state,destroy(){reset();input.removeEventListener?.('input',editing);root.document?.removeEventListener('visibilitychange',hide);}};
 }
  const api={mount,append,cleanPunctuation,joinFragments};if(typeof module==='object'&&module.exports)module.exports=api;else root.StorefrontVoice=api;
})(typeof globalThis==='object'?globalThis:this);
