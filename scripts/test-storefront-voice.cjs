const test=require('node:test'),assert=require('node:assert/strict');
const {mount}=require('../src/main/resources/static/storefront/storefront-voice.js');
const flush=()=>new Promise(r=>setImmediate(r)),sleep=ms=>new Promise(r=>setTimeout(r,ms));
function fixture(options={}){
 const element=()=>({value:'',hidden:false,parentElement:{hidden:true},setAttribute(k,v){this[k]=v;},dispatchEvent(){}});
 const button=element(),input=element(),status=element(),cancel=element(),notices=[],calls=[];
 let owner='journey',busy=false,clock=0,mediaCalls=0;
 const track={stopped:0,stop(){this.stopped++;},addEventListener(k,v){this[k]=v;}};
 const recorders=[],recognizers=[];
 class Recorder{
  static isTypeSupported(){return true;}
  constructor(){this.state='inactive';recorders.push(this);}
  start(){this.state='recording';}
  chunk(text){this.ondataavailable({data:new Blob([text],{type:'audio/webm'})});}
  stop(){this.state='inactive';this.chunk('final');setImmediate(()=>this.onstop?.());}
 }
 class Recognition{constructor(){recognizers.push(this);this.starts=0;}start(){this.starts++;}stop(){setImmediate(()=>this.onend?.());}abort(){} }
 const ui=mount({button,input,status,cancel,owner:()=>owner,busy:()=>busy,notice:v=>notices.push(v),now:()=>clock,
  Recorder,Recognition,mediaDevices:{getUserMedia:async()=>{mediaCalls++;return {getTracks:()=>[track]};}},getStatus:async()=>({available:true}),
  transcribe:async(blob,signal)=>{calls.push({blob,signal});return {text:'卡其色裤子'};},...options});
 return {ui,button,input,status,cancel,notices,calls,track,recorders,recognizers,owner:v=>owner=v,busy:v=>busy=v,clock:v=>clock=v,mediaCalls:()=>mediaCalls};
}
test('offline capture keeps all chunks and pauses until user explicitly stops',async()=>{
 const f=fixture();f.button.onclick();await flush();assert.equal(f.ui.state(),'listening');
 f.recorders[0].chunk('first');f.clock(40000);await sleep(1050);assert.equal(f.ui.state(),'listening');assert.equal(f.calls.length,0);
 f.recorders[0].chunk('last');f.button.onclick();await flush();await flush();assert.equal(f.ui.state(),'idle');
 assert.equal(await f.calls[0].blob.text(),'firstlastfinal');assert.equal(f.input.value,'卡其色裤子');assert.equal(f.track.stopped,1);f.ui.reset();
});
test('two minute explicit limit finalizes rather than silently truncating a pause',async()=>{
 const f=fixture();f.button.onclick();await flush();f.clock(121000);await sleep(1100);await flush();assert.equal(f.calls.length,1);assert.equal(f.ui.state(),'idle');f.ui.reset();
});
test('transcription appends to concurrent user edits and never erases existing text',async()=>{
 let complete;const f=fixture({transcribe:()=>new Promise(r=>complete=r)});f.input.value='原来的需求';f.button.onclick();await flush();f.button.onclick();await flush();
 f.input.value='我手动补充的新需求';complete({text:'不要牛仔裤'});await flush();assert.equal(f.input.value,'我手动补充的新需求，不要牛仔裤');f.ui.reset();
});
test('failed local transcription retries the same recording without another microphone grant',async()=>{
 let attempts=0;const seen=[];const f=fixture({transcribe:async blob=>{seen.push(blob);if(++attempts===1)throw Error('暂未完成');return {text:'保留上衣'};}});
 f.button.onclick();await flush();f.button.onclick();await flush();await flush();assert.equal(f.ui.state(),'error');
 f.button.onclick();await flush();assert.equal(f.input.value,'保留上衣');assert.equal(seen[0],seen[1]);assert.equal(f.mediaCalls(),1);f.ui.reset();
});
test('cancel aborts recognition and discards late result without altering text',async()=>{
 let complete,signal;const f=fixture({transcribe:(_b,s)=>{signal=s;return new Promise(r=>complete=r);}});
 f.input.value='保留';f.button.onclick();await flush();f.button.onclick();await flush();f.cancel.onclick();assert.equal(signal.aborted,true);
 complete({text:'错误旧结果'});await flush();assert.equal(f.input.value,'保留');assert.equal(f.ui.state(),'idle');
});
test('late microphone permission is released after cancel',async()=>{
 let grant;const track={stopCalls:0,stop(){this.stopCalls++;}};const f=fixture({mediaDevices:{getUserMedia:()=>new Promise(r=>grant=r)}});
 f.button.onclick();await flush();f.cancel.onclick();grant({getTracks:()=>[track]});await flush();assert.equal(track.stopCalls,1);assert.equal(f.recorders.length,0);
});
test('ended or changed session cannot receive old transcription',async()=>{
 let complete;const f=fixture({transcribe:()=>new Promise(r=>complete=r)});f.button.onclick();await flush();f.button.onclick();await flush();
 f.owner('another');complete({text:'上一位顾客'});await flush();assert.equal(f.input.value,'');f.ui.reset();
});
test('permission denial explains microphone access and preserves draft',async()=>{
 const error=Object.assign(Error('denied'),{name:'NotAllowedError'});const f=fixture({mediaDevices:{getUserMedia:async()=>{throw error;}}});
 f.input.value='原文';f.button.onclick();await flush();assert.equal(f.ui.state(),'error');assert.match(f.status.textContent,/允许/);assert.equal(f.input.value,'原文');f.ui.reset();
});
test('no speech never injects fabricated text',async()=>{
 const f=fixture({transcribe:async()=>({text:''})});f.input.value='原文';f.button.onclick();await flush();f.button.onclick();await flush();await flush();
 assert.equal(f.input.value,'原文');assert.equal(f.ui.state(),'idle');f.ui.reset();
});
test('busy or missing journey cannot request microphone',async()=>{
 const f=fixture();f.busy(true);f.button.onclick();await flush();f.busy(false);f.owner(null);f.button.onclick();await flush();assert.equal(f.mediaCalls(),0);f.ui.reset();
});
test('oversize recording releases microphone and does not submit an invalid partial clip',async()=>{
 const f=fixture();f.button.onclick();await flush();f.recorders[0].chunk('x'.repeat(4*1024*1024+1));await flush();
 assert.equal(f.ui.state(),'idle');assert.equal(f.calls.length,0);assert.equal(f.track.stopped,1);assert.match(f.notices.at(-1),/太长/);
});
test('browser fallback retains every final segment, deduplicates revisions and flushes interim',async()=>{
 const f=fixture({getStatus:async()=>({available:false})});f.button.onclick();await flush();const rec=f.recognizers[0];
 assert.equal(rec.continuous,true);assert.equal(rec.interimResults,true);
 const final=t=>Object.assign([{transcript:t}],{isFinal:true}),partial=t=>Object.assign([{transcript:t}],{isFinal:false});
 rec.onresult({results:[final('保留上衣'),partial('找裤子')]});rec.onresult({results:[final('保留上衣'),final('找裤子'),partial('不要黑色')]});
 assert.equal(f.input.value,'');f.button.onclick();await flush();assert.equal(f.input.value,'保留上衣找裤子不要黑色');
 rec.onresult({results:[final('不应追加')]});assert.equal(f.input.value,'保留上衣找裤子不要黑色');f.ui.reset();
});
test('browser pause restarts listening while explicit stop never restarts',async()=>{
 const f=fixture({getStatus:async()=>({available:false})});f.button.onclick();await flush();const rec=f.recognizers[0];
 rec.onend();await sleep(380);assert.equal(rec.starts,2);assert.equal(f.ui.state(),'listening');
 f.button.onclick();await flush();await sleep(380);assert.equal(rec.starts,2);assert.equal(f.ui.state(),'idle');f.ui.reset();
});
test('browser denial never loops permission or silently deletes recognized text',async()=>{
 const f=fixture({getStatus:async()=>({available:false})});f.button.onclick();await flush();const rec=f.recognizers[0];
 rec.onerror({error:'not-allowed'});rec.onend();await sleep(380);assert.equal(rec.starts,1);assert.equal(f.ui.state(),'error');f.ui.reset();
});

test('browser final fragments are assembled once after stop without punctuation at every pause',async()=>{
 const f=fixture({getStatus:async()=>({available:false})});f.input.value='已有草稿。';f.button.onclick();await flush();const rec=f.recognizers[0];
 const final=t=>Object.assign([{transcript:t}],{isFinal:true});
 for(const text of ['我想搞那种。','出去。','出去玩放松一下的。','欢快一点的穿搭。']){
  rec.onresult({results:[final(text)]});rec.onend();await sleep(380);
  assert.equal(f.input.value,'已有草稿。');assert.equal(f.ui.state(),'listening');
 }
 f.button.onclick();await flush();assert.equal(f.input.value,'已有草稿。我想搞那种出去出去玩放松一下的欢快一点的穿搭。');f.ui.reset();
});

test('repeated normal silence never exhausts a network-error retry counter',async()=>{
 const f=fixture({getStatus:async()=>({available:false})});f.button.onclick();await flush();const rec=f.recognizers[0];
 for(let i=0;i<5;i++){rec.onend();await sleep(380);assert.equal(f.ui.state(),'listening');}
 assert.equal(rec.starts,6);f.ui.reset();
});

test('punctuation cleanup preserves words, decimals, negative colors and user typing',()=>{
 const {cleanPunctuation,joinFragments,append}=require('../src/main/resources/static/storefront/storefront-voice.js');
 assert.equal(cleanPunctuation('出去。，玩。，'),'出去，玩，');
 assert.equal(joinFragments(['不要黑色。','灰色或者棕色长裤。']),'不要黑色灰色或者棕色长裤。');
 assert.equal(joinFragments(['POLO','XL','3.5米']),'POLO XL 3.5米');
 const input={value:'原文\n',dispatchEvent(){}};append(input,'新的语音。');assert.equal(input.value,'原文\n新的语音。');
});
