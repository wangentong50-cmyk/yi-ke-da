// Actual storefront HTML/JS in Chrome; isolated simulated APIs. No supplier, private photo or paid image calls.
const {test}=require('node:test'),assert=require('node:assert/strict');
const fs=require('node:fs/promises'),path=require('node:path'),http=require('node:http');
const {chromium}=require('playwright');
const root=path.resolve(__dirname,'../src/main/resources/static/storefront');
const pause=ms=>new Promise(r=>setTimeout(r,ms));
const session={authenticated:true,journeyId:'bound-action-journey',csrfToken:'local',principalType:'GUEST',journeyExpiresAt:new Date(Date.now()+3600000).toISOString()};
const actions=[{id:'TRY_ON',label:'试穿这套'},{id:'DISLIKE',label:'搭配不合适'}];
function history(){return [
 {role:'user',requestId:'old',text:'之前选的搭配'},
 {role:'assistant',requestId:'old',text:'黑上衣 + 灰裤子',actions},
 {role:'user',requestId:'latest',text:'换一套'},
 {role:'assistant',requestId:'latest',text:'白上衣 + 蓝裤子',actions}
];}
test('old-card confirmation, cancel, double-click, current action, refresh and rejected queued context',async()=>{
 const server=http.createServer(async(req,res)=>{try{
  const name=decodeURIComponent(new URL(req.url,'http://localhost').pathname).replace(/^\/storefront\/?/,'')||'index.html',file=path.resolve(root,name);
  if(!file.startsWith(root+path.sep)){res.writeHead(404).end();return;}
  res.setHeader('Content-Type',file.endsWith('.js')?'application/javascript':file.endsWith('.css')?'text/css':'text/html');res.end(await fs.readFile(file));
 }catch{res.writeHead(404).end();}});
 await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));let browser;
 try{
  browser=await chromium.launch({headless:true,channel:'chrome'});
  for(const viewport of [{width:1365,height:900},{width:390,height:844}]){
   const page=await browser.newPage({viewport}),errors=[],prepares=[],workflows=[];let reject=false;
   page.on('pageerror',e=>errors.push(e.message));
   await page.route('**/api/storefront/**',async route=>{
    const p=new URL(route.request().url()).pathname.slice('/api/storefront'.length);let data={};
    if(p==='/device')data={activated:true,storeName:'历史按钮测试'};
    else if(p==='/session'||p==='/sessions/activity')data=session;
    else if(p==='/timeline')data=history();
    else if(['/candidate-details','/photo-recognitions','/requests/active','/events'].includes(p))data=[];
    else if(p==='/person-photo')data={available:true,photoId:'person',readyForTryOn:true,imageUrl:''};
    else if(p==='/current-conditions')data={active:false};
    else if(p==='/recommendation-context')data={summary:''};
    else if(p.includes('/photo-consent'))data={granted:true,consentVersion:'local'};
    else if(p==='/photo-drafts/latest')data=null;
    else if(p==='/actions/prepare'){
     const body=route.request().postDataJSON();prepares.push(body);await pause(120);
     data={confirmationRequired:body.sourceRequestId==='old',summary:'黑上衣 + 灰裤子',contextToken:'approval-'+prepares.length,imageUrl:'/api/storefront/timeline-assets/old-board/1'};
    }else if(p.startsWith('/timeline-assets/')){
     await route.fulfill({status:200,contentType:'image/svg+xml',body:'<svg xmlns="http://www.w3.org/2000/svg" width="200" height="300"><rect width="200" height="300" fill="#444"/></svg>'});return;
    }else if(p==='/actions/workflow'){
     const body=route.request().postDataJSON();workflows.push(body);
     if(reject){await route.fulfill({status:409,contentType:'application/json',body:JSON.stringify({code:'ACTION_CONTEXT_CHANGED',message:'选款刚刚发生了变化，请再点一次'})});return;}
     data={requestId:route.request().headers()['x-storefront-request-id'],state:'COMPLETE',response:{accepted:true,reply:{text:'已提交对应搭配',attachments:[],actions:[]},actions:[]}};
    }
    await route.fulfill({status:200,contentType:'application/json',body:JSON.stringify(data)});
   });
   const address=`http://127.0.0.1:${server.address().port}/storefront/`;
   await page.goto(address);await page.waitForFunction(()=>document.querySelectorAll('#messages > .message').length===4);
   const old=()=>page.locator('#messages .message.assistant').filter({hasText:'黑上衣 + 灰裤子'}).first();
   const dialog=page.locator('#historicalActionDialog');
   await old().getByRole('button',{name:'试穿这套',exact:true}).click();await dialog.waitFor({state:'visible'});
   assert.equal(workflows.length,0);assert.equal(await page.locator('#messages > .message').count(),4);
   await dialog.getByRole('button',{name:'取消',exact:true}).click();await dialog.waitFor({state:'hidden'});assert.equal(workflows.length,0);
   // Two clicks while preparing/opening still produce one preview and one approval.
   const before=prepares.length;
   await old().getByRole('button',{name:'试穿这套',exact:true}).evaluate(el=>{el.click();el.click();});
   await dialog.waitFor({state:'visible'});assert.equal(prepares.length,before+1);
   assert.equal(await dialog.locator('[data-summary]').textContent(),'黑上衣 + 灰裤子');
   await dialog.getByRole('button',{name:'确认，用这套继续',exact:true}).click();
   await page.getByText('已提交对应搭配',{exact:true}).waitFor();assert.equal(workflows.length,1);
   assert.deepEqual(workflows[0],{actionId:'TRY_ON',sourceRequestId:'old',contextToken:'approval-2',confirmHistorical:true});
   // Latest card follows the same binding, without unnecessary confirmation.
   await page.locator('#messages .message.assistant').filter({hasText:'白上衣 + 蓝裤子'}).getByRole('button',{name:'试穿这套',exact:true}).click();
   await page.waitForFunction(()=>document.querySelectorAll('#messages .message.assistant').length===4);
   assert.equal(workflows.length,2);assert.equal(workflows[1].sourceRequestId,'latest');assert.equal(workflows[1].confirmHistorical,false);
   assert.equal(await dialog.isVisible(),false);
   // Restore history then cancel via Escape: no incomplete turn or workflow is sent.
   await page.reload();await page.waitForFunction(()=>document.querySelectorAll('#messages > .message').length===4);
   await old().getByRole('button',{name:'搭配不合适',exact:true}).click();await dialog.waitFor({state:'visible'});
   await page.keyboard.press('Escape');await dialog.waitFor({state:'hidden'});assert.equal(workflows.length,2);
   // If context changes between confirmation and queueing, show a short error and never open photo upload.
   reject=true;await old().getByRole('button',{name:'搭配不合适',exact:true}).click();await dialog.waitFor({state:'visible'});
   await dialog.getByRole('button',{name:'确认，用这套继续',exact:true}).click();await page.getByText('选款刚刚发生了变化，请再点一次',{exact:true}).waitFor();
   assert.equal(workflows.length,3);assert.equal(workflows[2].sourceRequestId,'old');
   assert.equal(await page.locator('#photoSourceDialog').isVisible().catch(()=>false),false);
   assert.deepEqual(errors,[]);console.log(`PASS ${viewport.width}x${viewport.height}: historical cancel/confirm, exact origin, current target, double-click, refresh and context-race error`);
   await page.close();
  }
 }finally{await browser?.close();await new Promise(resolve=>server.close(resolve));}
});
