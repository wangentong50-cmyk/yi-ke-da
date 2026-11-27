// Real Chrome microphone/MediaRecorder + real local SenseVoice. Synthetic WAV only; no cloud/model fees.
const {test}=require('node:test'),assert=require('node:assert/strict');
const fs=require('node:fs/promises'),path=require('node:path'),http=require('node:http'),readline=require('node:readline');
const {spawn}=require('node:child_process'),{once}=require('node:events'),{chromium}=require('playwright');
const root=path.resolve(__dirname,'..'),staticRoot=path.join(root,'src/main/resources/static/storefront');
const sleep=ms=>new Promise(r=>setTimeout(r,ms));
test('long pause survives real recording; offline result is editable, never auto-sent, and IME Enter is safe',async()=>{
 const worker=spawn(path.join(root,'.runtime/speech/venv/Scripts/python.exe'),['-u',path.join(root,'scripts/offline-speech-worker.py'),'--model-directory',path.join(root,'.runtime/speech/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17'),'--ffmpeg','ffmpeg'],{cwd:root,windowsHide:true,stdio:['pipe','pipe','ignore']});
 const lines=readline.createInterface({input:worker.stdout});let readyResolve;const ready=new Promise(r=>readyResolve=r),waiting=new Map();
 lines.on('line',line=>{const value=JSON.parse(line);if(value.ready)readyResolve();else{waiting.get(value.id)?.(value);waiting.delete(value.id);}});
 const server=http.createServer(async(req,res)=>{try{const name=decodeURIComponent(new URL(req.url,'http://localhost').pathname).replace(/^\/storefront\/?/,'')||'index.html',file=path.resolve(staticRoot,name);
  if(!file.startsWith(staticRoot+path.sep)){res.writeHead(404).end();return;}res.setHeader('Content-Type',file.endsWith('.js')?'application/javascript':file.endsWith('.css')?'text/css':'text/html');res.end(await fs.readFile(file));
 }catch{res.writeHead(404).end();}});
 await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));let browser;
 try{
  await Promise.race([ready,sleep(20000).then(()=>{throw Error('Local ASR worker did not start');})]);
  const audio=path.join(root,'target/speech-audio-tests/wav/eight-second-pause.wav');
  browser=await chromium.launch({headless:true,channel:process.env.SPEECH_BROWSER_CHANNEL||'chrome',args:['--use-fake-device-for-media-stream','--use-fake-ui-for-media-stream','--use-file-for-fake-audio-capture='+audio]});
  for(const size of [{width:1365,height:900},{width:390,height:844}]){
   const page=await browser.newPage({viewport:size,permissions:['microphone']}),errors=[],activity=[];page.on('pageerror',e=>errors.push(e.message));let sends=0,transcriptions=0;
   await page.addInitScript(()=>{const realNow=Date.now;window.speechTestClockSkew=0;Date.now=()=>realNow()+window.speechTestClockSkew;});
   const session={authenticated:true,journeyId:'speech-'+size.width,csrfToken:'local-test',principalType:'GUEST',journeyExpiresAt:new Date(Date.now()+3600000).toISOString()};
   await page.route('**/api/storefront/**',async route=>{
    const p=new URL(route.request().url()).pathname.slice('/api/storefront'.length);let data={};
    if(p==='/device')data={activated:true,storeName:'离线语音测试'};
    else if(p==='/session')data=session;
    else if(p==='/sessions/activity'){activity.push(route.request().postDataJSON());data=session;}
    else if(['/timeline','/candidate-details','/photo-recognitions','/requests/active','/events'].includes(p))data=[];
    else if(p==='/person-photo')data={available:false};
    else if(p==='/current-conditions')data={active:false};
    else if(p==='/recommendation-context')data={summary:''};
    else if(p==='/photo-drafts/latest')data=null;
    else if(p==='/speech/status')data={available:true,ready:true,offline:true,maxDurationSeconds:120};
    else if(p==='/speech/transcribe'){
     transcriptions++;const body=route.request().postDataBuffer(),type=route.request().headers()['content-type'];
     const boundary=type.match(/boundary=(?:"([^"]+)"|([^;]+))/),marker=boundary[1]||boundary[2];
     const start=body.indexOf(Buffer.from('\r\n\r\n'))+4,end=body.lastIndexOf(Buffer.from('\r\n--'+marker));assert.ok(start>3&&end>start);
     const id='browser-'+size.width+'-'+transcriptions;
     const result=new Promise(resolve=>waiting.set(id,resolve));worker.stdin.write(JSON.stringify({id,audio:body.subarray(start,end).toString('base64')})+'\n');
     data=await result;assert.ok(!data.error,JSON.stringify(data));
    }else if(p==='/messages'){sends++;data={text:'已收到你的完整需求',attachments:[],actions:[],kind:'TEXT'};}
    await route.fulfill({status:200,contentType:'application/json',body:JSON.stringify(data)});
   });
   await page.goto(`http://127.0.0.1:${server.address().port}/storefront/`);await page.locator('#guide').waitFor();
   await page.locator('#prompt').fill('保留原来的需求');await page.getByRole('button',{name:'语音输入',exact:true}).click();
   await page.getByRole('button',{name:'结束语音输入',exact:true}).waitFor();
   await sleep(11000);assert.equal(await page.locator('#voiceButton').getAttribute('aria-pressed'),'true','8 second speech pause must not stop microphone');
   assert.equal(await page.locator('#sendButton').isDisabled(),true);assert.equal(sends,0);assert.equal(transcriptions,0);
   // Advance the 30s renewal throttle, without replacing real browser audio capture or waiting a minute.
   await page.evaluate(()=>{window.speechTestClockSkew=31000;});await sleep(5200);
   await page.locator('#prompt').fill('我手动补充的需求');await sleep(5300);await page.getByRole('button',{name:'结束语音输入',exact:true}).click();
   await page.waitForFunction(()=>document.querySelector('#voiceButton').getAttribute('aria-label')==='语音输入',{timeout:20000});
   const text=await page.locator('#prompt').inputValue();assert.ok(text.startsWith('我手动补充的需求'));assert.match(text,/卡其/);assert.match(text,/不要/);assert.match(text,/牛仔/);assert.equal(sends,0);assert.equal(transcriptions,1);
   assert.ok(activity.some(value=>value.processing===true),'recording counts as active processing, never idle expiry');
   await page.locator('#prompt').evaluate(el=>el.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',isComposing:true,bubbles:true,cancelable:true})));await sleep(200);assert.equal(sends,0,'IME composition must not submit chat');
   await page.locator('#sendButton').click();await page.getByText('已收到你的完整需求',{exact:true}).waitFor();assert.equal(sends,1);assert.deepEqual(errors,[]);
   console.log(`PASS ${size.width}x${size.height}: actual recorded WebM,8s pause, local ASR, concurrent edits, manual send, IME composition`);await page.close();
  }
 }finally{await browser?.close();worker.stdin.end();worker.kill();lines.close();server.closeAllConnections();await new Promise(resolve=>server.close(resolve));}
});
