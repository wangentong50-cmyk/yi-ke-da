// Actual storefront code, local simulated API/images. Never submits a provider job.
const {test}=require('node:test'),assert=require('node:assert/strict');
const fs=require('node:fs/promises'),path=require('node:path'),http=require('node:http');
const {chromium}=require('playwright');
const root=path.resolve(__dirname,'../src/main/resources/static/storefront');
const sleep=ms=>new Promise(r=>setTimeout(r,ms));
const session={authenticated:true,journeyId:'result-order-journey',csrfToken:'local',principalType:'GUEST',journeyExpiresAt:new Date(Date.now()+3600000).toISOString()};
const image='<svg xmlns="http://www.w3.org/2000/svg" width="700" height="1400"><rect width="700" height="1400" fill="#5686ac"/></svg>';
function history(){return Array.from({length:32},(_,n)=>({role:n%2?'assistant':'user',requestId:'turn-'+Math.floor(n/2),text:'普通对话 '+n,attachments:[],actions:n===31?[{id:'TRY_ON',label:'试穿这套',primary:true}]:[]}));}
async function order(page){return page.locator('#messages').evaluate(el=>[...el.children].filter(n=>n.classList.contains('message')).map(n=>({request:n.chatRequestId||'',event:n.chatEventId||0,text:n.querySelector('.bubble p')?.textContent})));}
function verify(rows){
 for(const [request,id] of [['turn-3',20],['turn-11',21]]){
  const anchor=rows.findLastIndex(n=>n.request===request&&!n.event),result=rows.findIndex(n=>n.event===id);
  assert.equal(result,anchor+1,'each result stays immediately after its originating reply');
  assert.equal(rows.filter(n=>n.event===id).length,1);
 }
}
test('try-on results retain originating turns across live arrival, refresh, re-entry and slow reads',async()=>{
 const server=http.createServer(async(req,res)=>{try{
  const name=decodeURIComponent(new URL(req.url,'http://localhost').pathname).replace(/^\/storefront\/?/,'')||'index.html';const file=path.resolve(root,name);
  if(!file.startsWith(root+path.sep)){res.writeHead(404).end();return;}
  res.setHeader('Content-Type',file.endsWith('.js')?'application/javascript':file.endsWith('.css')?'text/css':'text/html');res.end(await fs.readFile(file));
 }catch{res.writeHead(404).end();}});
 await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));let browser;
 try{
  browser=await chromium.launch({headless:true,channel:'chrome'});
  for(const size of [{width:1365,height:900},{width:390,height:844}]){
   const page=await browser.newPage({viewport:size}),errors=[];page.on('pageerror',e=>errors.push(e.message));
   let timeline=history(),events=[],failFirst=true,liveRequest='',readyAt=0;
   await page.route('**/api/storefront/**',async route=>{
    const url=new URL(route.request().url()),p=url.pathname.slice('/api/storefront'.length);let data={};
    if(p.startsWith('/assets/')){
     if(p==='/assets/a/1'&&failFirst){await route.fulfill({status:503,body:'retry'});return;}
     if(p==='/assets/a/1')await sleep(500);
     await route.fulfill({status:200,contentType:'image/svg+xml',body:image});return;
    }
    if(p==='/device')data={activated:true,storeName:'顺序测试'};
    else if(p==='/session'||p==='/sessions/activity')data=session;
    else if(p==='/timeline')data=timeline;
    else if(p==='/candidate-details'||p==='/photo-recognitions'||p==='/requests/active')data=[];
    else if(p==='/person-photo')data={available:true,photoId:'person',readyForTryOn:true,imageUrl:''};
    else if(p==='/current-conditions')data={active:false};
    else if(p==='/recommendation-context')data={summary:''};
    else if(p.includes('/photo-consent'))data={granted:true,consentVersion:'local'};
    else if(p==='/photo-drafts/latest')data=null;
    else if(p==='/events')data=events.filter(e=>e.id>Number(url.searchParams.get('after')||0));
    else if(p==='/actions/prepare')data={confirmationRequired:false,contextToken:'fixture-approval'};
    else if(p==='/actions/workflow'){
     liveRequest=route.request().headers()['x-storefront-request-id'];readyAt=Date.now()+4200;
     events.push({id:22,kind:'IMAGE',taskId:'task-live',sourceRequestId:liveRequest,text:'这次试穿已完成',imageUrl:'/api/storefront/assets/c/1'});
     data={requestId:liveRequest,state:'RUNNING'};
    }else if(p.startsWith('/requests/')&&liveRequest){
     const done=Date.now()>=readyAt;data={requestId:liveRequest,state:done?'COMPLETE':'RUNNING',response:{accepted:true,reply:{text:'试穿已经开始',attachments:[],actions:[]}}};
     if(done&&!timeline.some(n=>n.requestId===liveRequest))timeline.push({role:'user',requestId:liveRequest,text:'试穿这套'},{role:'assistant',requestId:liveRequest,text:'试穿已经开始'});
    }
    await route.fulfill({status:200,contentType:'application/json',body:JSON.stringify(data)});
   });
   const address=`http://127.0.0.1:${server.address().port}/storefront/`;
   await page.goto(address);await page.waitForFunction(()=>document.querySelectorAll('#messages > .message').length===32);
   // Historical reading position must survive inserting an older result above the viewport.
   await page.locator('#messages').hover();await page.mouse.wheel(0,-650);await sleep(180);
   const before=await page.locator('#messages').evaluate(el=>{const top=el.getBoundingClientRect().top;const n=[...el.children].find(n=>n.chatScrollKey&&n.getBoundingClientRect().bottom>top+1);return {key:n.chatScrollKey,offset:n.getBoundingClientRect().top-top};});
   events=[{id:20,kind:'IMAGE',taskId:'a',sourceRequestId:'turn-3',text:'第一套试穿',imageUrl:'/api/storefront/assets/a/1'},
           {id:21,kind:'IMAGE',taskId:'b',sourceRequestId:'turn-11',text:'第二套试穿',imageUrl:'/api/storefront/assets/b/1'}];
   await page.getByText('第二套试穿',{exact:true}).waitFor({timeout:10000});
   assert.equal(await page.getByText('第一套试穿',{exact:true}).count(),0,'failed first image must not block second result');
   failFirst=false;await page.getByText('第一套试穿',{exact:true}).waitFor({timeout:10000});verify(await order(page));
   const offset=await page.locator('#messages').evaluate((el,b)=>[...el.children].find(n=>n.chatScrollKey===b.key).getBoundingClientRect().top-el.getBoundingClientRect().top,before);
   assert.ok(Math.abs(offset-before.offset)<3,'historical reading position stays within 3px');
   const initial=await order(page);
   await page.reload();await page.getByText('第一套试穿',{exact:true}).waitFor({timeout:10000});verify(await order(page));assert.deepEqual(await order(page),initial);
   await page.goto('about:blank');await page.goto(address);await page.getByText('第一套试穿',{exact:true}).waitFor({timeout:10000});verify(await order(page));assert.deepEqual(await order(page),initial);
   await page.getByRole('button',{name:'试穿这套',exact:true}).click();
   await page.getByText('这次试穿已完成',{exact:true}).waitFor({timeout:10000});
   await page.getByText('试穿已经开始',{exact:true}).waitFor({timeout:10000});
   let rows=await order(page),anchor=rows.findLastIndex(n=>n.request===liveRequest&&!n.event);
   assert.equal(rows.findIndex(n=>n.event===22),anchor+1,'completion received before reply is rebound when reply arrives');
   await page.reload();await page.getByText('这次试穿已完成',{exact:true}).waitFor({timeout:10000});
   await page.getByText('第一套试穿',{exact:true}).waitFor({timeout:10000});
   rows=await order(page);verify(rows);anchor=rows.findLastIndex(n=>n.request===liveRequest&&!n.event);assert.equal(rows.findIndex(n=>n.event===22),anchor+1);
   assert.deepEqual(errors,[]);console.log(`PASS ${size.width}x${size.height}: two task origins, failed/slow read, refresh, re-entry, live reply race, historical scroll`);await page.close();
  }
 }finally{await browser?.close();server.closeAllConnections();await new Promise(resolve=>server.close(resolve));}
});
