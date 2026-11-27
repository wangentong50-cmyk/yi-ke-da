// Local static app + simulated API only. No accounts, private photos or model/provider calls.
const {test}=require('node:test');
const assert=require('node:assert/strict');
const fs=require('node:fs/promises'),path=require('node:path'),http=require('node:http');
const {chromium}=require('playwright');
const root=path.resolve(__dirname,'../src/main/resources/static/storefront');
const pixel=Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAusB9Wl6QWQAAAAASUVORK5CYII=','base64');
const sleep=ms=>new Promise(r=>setTimeout(r,ms));
const session={authenticated:true,journeyId:'scroll-test-journey',csrfToken:'local-only',principalType:'GUEST',journeyExpiresAt:new Date(Date.now()+3600000).toISOString()};
const history=()=>Array.from({length:36},(_,n)=>({role:n%2?'assistant':'user',requestId:'history-turn-'+Math.floor(n/2),text:`历史消息 ${n}：保留衣服、颜色和搭配条件。`,attachments:n%9===0?[{name:'历史衣物 '+n,mediaType:'image/png',dataUrl:'/api/storefront/timeline-assets/history-'+n+'/1'}]:[],actions:[]}));
async function viewport(page){return page.locator('#messages').evaluate(el=>{
 const top=el.getBoundingClientRect().top;
 const node=[...el.querySelectorAll(':scope > .message')].find(n=>n.getBoundingClientRect().bottom>top+1);
 return {key:node?.chatScrollKey,offset:node?.getBoundingClientRect().top-top,scrollTop:el.scrollTop,bottom:el.scrollHeight-el.clientHeight-el.scrollTop};
});}
async function sameReading(page,before){const after=await page.locator('#messages').evaluate((el,before)=>{
 const node=[...el.children].find(n=>n.chatScrollKey===before.key);
 return node?node.getBoundingClientRect().top-el.getBoundingClientRect().top:null;
},before);assert.notEqual(after,null,'visible message survives timeline refresh');assert.ok(Math.abs(after-before.offset)<3,`reading offset moved ${after-before.offset}px`);}
async function readOlder(page){await page.locator('#messages').hover();await page.mouse.wheel(0,-1100);await sleep(160);const before=await viewport(page);assert.ok(before.bottom>400);return before;}

test('real app keeps photo-upload and background-layout reading position on desktop and mobile',async()=>{
 const server=http.createServer(async(req,res)=>{
  try{const name=decodeURIComponent(new URL(req.url,'http://localhost').pathname).replace(/^\/storefront\/?/,'')||'index.html';const file=path.resolve(root,name);
   if(!file.startsWith(root+path.sep)){res.writeHead(404).end();return;}
   const data=await fs.readFile(file);res.setHeader('Content-Type',file.endsWith('.js')?'application/javascript':file.endsWith('.css')?'text/css':'text/html');res.end(data);
  }catch{res.writeHead(404).end();}
 });
 await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
 let browser;
 try{
  browser=await chromium.launch({headless:true,channel:'chrome'});
  for(const size of [{width:1365,height:900},{width:390,height:844}]){
   const page=await browser.newPage({viewport:size});const errors=[];page.on('pageerror',e=>errors.push(e.message));
   let timeline=history(),events=[],ops=[],draft=false,complete=false,slow=false,timelineReads=0;
   await page.route('**/api/storefront/**',async route=>{
    const url=new URL(route.request().url()),p=url.pathname.slice('/api/storefront'.length);let data={};
    if(p.startsWith('/timeline-assets/')||p==='/test-result-image'){
     if(slow)await sleep(950);
     await route.fulfill({status:200,contentType:'image/svg+xml',body:'<svg xmlns="http://www.w3.org/2000/svg" width="700" height="1500"><rect width="700" height="1500" fill="#7195ac"/></svg>'});return;
    }
    if(p==='/device')data={activated:true,storeName:'滚动测试'};
    else if(p==='/session'||p==='/sessions/activity')data=session;
    else if(p==='/timeline'){timelineReads++;data=timeline;}
    else if(p==='/candidate-details')data=[];
    else if(p==='/person-photo')data=complete?{available:true,photoId:'fixture-person',readyForTryOn:true,imageUrl:'/api/storefront/timeline-assets/person-side/1'}:{available:false};
    else if(p==='/current-conditions')data={active:false};
    else if(p==='/recommendation-context')data={summary:''};
    else if(p.includes('/photo-consent'))data={granted:true,consentVersion:'local'};
    else if(p==='/photo-recognitions'||p==='/events')data=p==='/events'?events.filter(e=>e.id>Number(url.searchParams.get('after')||0)):[];
    else if(p==='/requests/active')data=ops;
    else if(p==='/photo-drafts/latest')data=null;
    else if(p==='/photo-drafts'&&route.request().method()==='POST'){draft=true;data={id:'photo-draft',state:'WAITING'};}
    else if(p==='/photo-drafts/photo-draft')data={id:'photo-draft',state:complete?'COMPLETE':'WAITING'};
    await route.fulfill({status:200,contentType:'application/json',body:JSON.stringify(data)});
   });
   await page.goto(`http://127.0.0.1:${server.address().port}/storefront/`);
   await page.waitForFunction(()=>document.querySelectorAll('#messages > .message').length===36);
   await sleep(350);assert.ok((await viewport(page)).bottom<3,'restored history initially follows bottom');
   let before=await readOlder(page);
   slow=true;events=[{id:1,kind:'IMAGE',taskId:'background-1',text:'后台试穿图完成',imageUrl:'/api/storefront/test-result-image'}];
   await page.getByText('后台试穿图完成',{exact:true}).waitFor();await sleep(1200);await sameReading(page,before);
   ops=[{requestId:'progress',state:'RUNNING',progress:{stage:'RETRIEVING',previews:[{name:'预览',dataUrl:'data:image/png;base64,'+pixel.toString('base64')}]}}];
   await page.locator('#pipelinePreview').waitFor();await sameReading(page,before);
   ops=[{requestId:'progress',state:'COMPLETE'}];await page.locator('#pipelinePreview').waitFor({state:'detached'});await sameReading(page,before);
   // A new user upload intentionally shows the just-sent photo; later polling must not steal history reading.
   const chooser=page.waitForEvent('filechooser');await page.locator('#attachButton').click();await (await chooser).setFiles({name:'fixture.png',mimeType:'image/png',buffer:pixel});
   await sleep(160);await sameReading(page,before);
   await page.locator('#sendButton').click();await page.waitForFunction(()=>[...document.querySelectorAll('#messages .message.user')].some(n=>n.textContent.includes('照片已收到')));
   assert.ok(draft);await sleep(200);assert.ok((await viewport(page)).bottom<3,'own upload follows bottom');
   before=await readOlder(page);
   timeline=[...history(),{role:'user',text:'上传的照片',attachments:[{name:'上传照片',dataUrl:'/api/storefront/timeline-assets/new-photo/1'}]},{role:'assistant',text:'已识别，想配上衣还是裤子？',attachments:[],actions:[]}];
   const previousReads=timelineReads;complete=true;
   await page.waitForFunction(()=>[...document.querySelectorAll('#messages .message.assistant')].some(n=>n.textContent.includes('已识别，想配上衣还是裤子')));
   assert.ok(timelineReads>previousReads,'photo completion really restored timeline');await sameReading(page,before);await sleep(1200);await sameReading(page,before);
   // Returning to the end enables following again, including late images and client-height changes.
   await page.locator('#messages').hover();await page.mouse.wheel(0,100000);await sleep(180);
   events=[{id:2,kind:'IMAGE',taskId:'background-2',text:'新的搭配图片',imageUrl:'/api/storefront/test-result-image'}];
   await page.getByText('新的搭配图片',{exact:true}).waitFor();await sleep(1200);assert.ok((await viewport(page)).bottom<3,'late image follows only when already at bottom');
   const clientBefore=await page.locator('#messages').evaluate(el=>el.clientHeight);
   await page.locator('#taskStatus').evaluate(el=>{el.hidden=false;el.style.height='76px';});await sleep(180);
   assert.ok(await page.locator('#messages').evaluate((el,h)=>el.clientHeight<h,clientBefore));assert.ok((await viewport(page)).bottom<3,'composer/status resize keeps bottom');
   assert.deepEqual(errors,[]);await page.close();
   console.log(`PASS ${size.width}x${size.height}: upload, slow images, timeline rebuild, history reading, progress add/remove, bottom follow and resize`);
  }
 }finally{await browser?.close();await new Promise(resolve=>server.close(resolve));}
});
