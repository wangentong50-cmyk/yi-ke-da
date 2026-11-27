// Actual storefront UI, simulated local API. No model or paid image requests.
const {test}=require('node:test'),assert=require('node:assert/strict');
const fs=require('node:fs/promises'),path=require('node:path'),http=require('node:http');
const {chromium}=require('playwright');
const root=path.resolve(__dirname,'../src/main/resources/static/storefront');
const out=path.resolve(__dirname,'../target/quote-ui-20261030/ui');
const sleep=ms=>new Promise(r=>setTimeout(r,ms));
const image='<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 300 400"><rect width="300" height="400" fill="white"/><path d="M92 50L123 35Q150 60 177 35L208 50L268 115L225 150L200 128V360H100V128L75 150L32 115Z" fill="#7193a1" stroke="#486572" stroke-width="3"/><path d="M123 35Q150 90 177 35M150 80V360" fill="none" stroke="white" stroke-width="3"/></svg>';
const pantsImage='<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 300 400"><rect width="300" height="400" fill="white"/><path d="M80 35H220L235 365H165L150 165L135 365H65Z" fill="#969997" stroke="#6e7371" stroke-width="3"/><path d="M80 60H220M150 62V165M91 70V115H120M209 70V115H180" fill="none" stroke="white" stroke-width="3"/></svg>';
async function server(){const value=http.createServer(async(req,res)=>{try{
 const name=decodeURIComponent(new URL(req.url,'http://localhost').pathname).replace(/^\/storefront\/?/,'')||'index.html',file=path.resolve(root,name);
 if(!file.startsWith(root+path.sep))throw Error('outside');
 res.setHeader('Content-Type',file.endsWith('.js')?'application/javascript':file.endsWith('.css')?'text/css':'text/html');res.end(await fs.readFile(file));
 }catch{res.writeHead(404).end();}});await new Promise(r=>value.listen(0,'127.0.0.1',r));return value;}
test('four quotes preserve click order, support removal, legacy restore and ignore late results',async()=>{
 const browser=await chromium.launch({headless:true,channel:'chrome'}),page=await browser.newPage();
 try{
  await page.route('http://fixture.test/**',route=>route.fulfill({contentType:'text/html',body:'<textarea id="text"></textarea><div id="quotes"></div>'}));
  await page.goto('http://fixture.test/');
  await page.addScriptTag({path:path.join(root,'storefront-quotes.js')});
  const result=await page.evaluate(async()=>{
   // Storage is explicitly local to this component fixture, never a customer's browser.
   const memory=new Map();Object.defineProperty(window,'sessionStorage',{value:{setItem:(k,v)=>memory.set(k,v),getItem:k=>memory.get(k)||null,removeItem:k=>memory.delete(k)}});
   const queue=[],toasts=[];let journey='fixture';const mod=StorefrontQuotes.mount({container:document.querySelector('#quotes'),read:(url,options)=>new Promise((resolve,reject)=>queue.push({resolve,reject,selector:JSON.parse(options.body)})),journey:()=>journey,headers:()=>({}),prompt:()=>document.querySelector('#text'),available:()=>true,toast:t=>toasts.push(t)});
   mod.session(journey);const selector=n=>({requestId:'source-'+n,role:'assistant',index:0,eventId:0});
   const requests=[1,2,3,4].map(n=>mod.choose(selector(n)));await mod.choose(selector(1));await mod.choose(selector(5));
   const pendingCount=mod.count(),pendingReady=mod.ready();
   for(const n of [3,1,2,0])queue[n].resolve({selector:queue[n].selector,kind:'CATALOG_ITEM',name:'商品'+n,url:''});await Promise.all(requests);
   const order=mod.selectors().map(s=>s.requestId);document.querySelector('[aria-label="取消第2张图片引用"]').click();const removed=mod.selectors().map(s=>s.requestId);
   mod.clear();const late=mod.choose(selector(8));mod.clear();queue[4].resolve({selector:selector(8),kind:'CATALOG_ITEM'});await late;const cleared=mod.count();
   memory.set('storefront-image-quote:legacy',JSON.stringify({selector:selector(9),kind:'CATALOG_ITEM',name:'旧引用'}));journey='legacy';mod.session(journey);const legacy=mod.count();
   const failing=mod.choose(selector(10));queue[5].reject(new Error('失效'));await failing;const failureRetains=mod.selectors().map(s=>s.requestId);
   const cross=mod.choose(selector(11));journey='new';mod.session(journey);queue[6].resolve({selector:selector(11),kind:'CATALOG_ITEM'});await cross;
   return {pendingCount,pendingReady,order,removed,cleared,legacy,failureRetains,cross:mod.count(),toasts};
  });
  assert.equal(result.pendingCount,4);assert.equal(result.pendingReady,false);
  assert.deepEqual(result.order,['source-1','source-2','source-3','source-4']);assert.deepEqual(result.removed,['source-1','source-3','source-4']);
  assert.equal(result.cleared,0);assert.equal(result.legacy,1);assert.deepEqual(result.failureRetains,['source-9']);assert.equal(result.cross,0);
  assert.ok(result.toasts.some(t=>t.includes('已经引用')));assert.ok(result.toasts.some(t=>t.includes('最多引用4')));
 }finally{await browser.close();}
});
test('desktop and mobile submit multiple quotes with text, retain on failure and restore timeline',async()=>{
 const host=await server(),browser=await chromium.launch({headless:true,channel:'chrome'});await fs.mkdir(out,{recursive:true});
 try{for(const size of [{width:1365,height:900},{width:390,height:844}]){
  const page=await browser.newPage({viewport:size}),errors=[],sent=[],mutations=[];page.on('pageerror',e=>errors.push(e.message));let fail=true;
  const session={authenticated:true,journeyId:'multi-'+size.width,csrfToken:'local',principalType:'GUEST',journeyExpiresAt:new Date(Date.now()+3600000).toISOString()};
  let timeline=[{role:'assistant',requestId:'tops',text:'上衣',attachments:[0,1].map((n)=>({mediaType:'image/svg+xml',dataUrl:'/api/storefront/assets/top-'+n+'/1',name:'上衣'+n,selectionRank:n+1,selectionAction:{type:'CATALOG_CANDIDATE',candidateId:'top-'+n}})),actions:[]},
   {role:'assistant',requestId:'bottoms',text:'裤子',attachments:[0,1].map((n)=>({mediaType:'image/svg+xml',dataUrl:'/api/storefront/assets/bottom-'+n+'/1',name:'裤子'+n,selectionRank:n+1,selectionAction:{type:'CATALOG_CANDIDATE',candidateId:'bottom-'+n}})),actions:[]}];
  await page.route('**/api/storefront/**',async route=>{
   const req=route.request(),url=new URL(req.url()),p=url.pathname.slice('/api/storefront'.length);let data={};
   if(req.method()==='POST')mutations.push(p);
   if(p.startsWith('/assets/')){await route.fulfill({status:200,contentType:'image/svg+xml',body:p.includes('bottom')?pantsImage:image});return;}
   if(p==='/device')data={activated:true,storeName:'多图测试'};
   else if(p==='/session'||p==='/sessions/activity')data=session;
   else if(p==='/timeline')data=timeline;
   else if(['/candidate-details','/photo-recognitions','/requests/active','/events'].includes(p))data=[];
   else if(p==='/person-photo')data={available:false,readyForTryOn:false};
   else if(p==='/current-conditions')data={active:false};
   else if(p==='/recommendation-context')data={summary:''};
   else if(p.includes('/photo-consent'))data={granted:true,consentVersion:'local'};
   else if(p==='/photo-drafts/latest')data=null;
   else if(p==='/image-quotes/prepare'){const s=req.postDataJSON();await sleep(s.requestId==='tops'?180:10);data={selector:s,kind:'CATALOG_ITEM',name:s.requestId==='tops'?'蓝色上衣':'灰色裤子',url:'/api/storefront/assets/'+s.requestId+'-'+s.index+'/1'};}
   else if(p==='/messages'){
    const raw=req.postDataBuffer().toString('utf8'),field=n=>raw.match(new RegExp('name="'+n+'"\\r\\n\\r\\n([\\s\\S]*?)\\r\\n--'))?.[1];
    const quotes=JSON.parse(field('imageQuotes'));sent.push({text:field('text'),quotes});
    if(fail){fail=false;await route.fulfill({status:503,contentType:'application/json',body:JSON.stringify({message:'模拟临时失败，引用应保留'})});return;}
    const requestId=req.headers()['x-storefront-request-id'];timeline.push({role:'user',requestId,text:field('text'),attachments:[],actions:[],quotes:quotes.map(s=>({selector:s,kind:'CATALOG_ITEM',name:'已引用商品',url:'/api/storefront/assets/x/1'}))});
    data={requestId,state:'COMPLETE',httpStatus:200,response:{kind:'TEXT',text:'两件已组合',attachments:[],actions:[]}};
   }
   await route.fulfill({status:200,contentType:'application/json',body:JSON.stringify(data)});
  });
  await page.goto(`http://127.0.0.1:${host.address().port}/storefront/`);await page.locator('.quote-image-button').nth(3).waitFor();
  await page.locator('.quote-image-button').nth(0).click();await page.locator('.quote-image-button').nth(2).click();
  await page.locator('#imageQuoteDraft .image-quote-name').filter({hasText:'蓝色上衣'}).waitFor();
  const draftBox=await page.locator('#imageQuoteDraft .image-quote-preview').first().boundingBox();
  assert.ok(draftBox.width>=85&&Math.abs(draftBox.width-draftBox.height)<1,'draft thumbnail is a useful square');
  assert.equal(await page.locator('#imageQuoteDraft .image-quote-thumb').first().evaluate(n=>getComputedStyle(n).objectFit),'contain');
  const beforePreview=mutations.length;
  await page.locator('#prompt').fill('放大查看时保留这段话');
  await page.locator('#imageQuoteDraft .image-quote-preview').nth(1).click();await page.locator('#imagePreviewDialog').waitFor({state:'visible'});
  assert.equal(await page.locator('#imagePreviewPosition').innerText(),'2 / 2');
  assert.equal(await page.locator('#imagePreviewTitle').innerText(),'灰色裤子');
  await page.locator('#previousPreview').click();await page.waitForFunction(()=>document.querySelector('#imagePreviewTitle').textContent==='蓝色上衣');
  await page.locator('#closeImagePreview').click();await page.locator('#imagePreviewDialog').waitFor({state:'hidden'});
  assert.equal(await page.locator('#prompt').inputValue(),'放大查看时保留这段话');
  assert.equal(await page.locator('#imageQuoteDraft .image-quote').count(),2);assert.equal(mutations.length,beforePreview,'preview does not submit or run actions');
  await page.locator('#prompt').fill('把这件上衣和这条裤子组合，不用试穿');await page.locator('#sendButton').click();
  try{await page.getByText('模拟临时失败，引用应保留',{exact:true}).waitFor({timeout:10000});}catch(e){throw Error(JSON.stringify({sent,errors,body:(await page.locator('body').innerText()).slice(-1600)}));}assert.equal(await page.locator('#imageQuoteDraft .image-quote').count(),2);
  await page.locator('.quote-image-button').nth(1).click();await page.locator('.quote-image-button').nth(3).click();
  await page.waitForFunction(()=>document.querySelectorAll('#imageQuoteDraft .image-quote-name').length===4&&![...document.querySelectorAll('#imageQuoteDraft .image-quote-name')].some(n=>n.textContent==='正在引用…'));
  await page.waitForFunction(()=>[...document.querySelectorAll('#imageQuoteDraft img')].every(n=>n.complete&&n.naturalWidth>0));
  await page.screenshot({path:path.join(out,'four-quotes-'+size.width+'.png')});
  assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=window.innerWidth+1));
  await page.reload();await page.locator('#imageQuoteDraft .image-quote').nth(3).waitFor();assert.equal(await page.locator('#imageQuoteDraft .image-quote').count(),4);
  await page.locator('#imageQuoteDraft .image-quote-remove').nth(3).click();await page.locator('#imageQuoteDraft .image-quote-remove').nth(2).click();
  await page.locator('#prompt').fill('这两件组合，不用试穿');await page.locator('#sendButton').click();await page.getByText('两件已组合',{exact:true}).waitFor();
  assert.equal(await page.locator('#imageQuoteDraft').isVisible(),false);assert.equal(sent.length,2);
  for(const entry of sent){assert.equal(entry.quotes.length,2);assert.deepEqual(entry.quotes.map(q=>q.requestId),['tops','bottoms']);assert.ok(entry.text.includes('不用试穿'));}
  await page.reload();await page.locator('.user .message-quote-list .image-quote').nth(1).waitFor();
  const historyBox=await page.locator('.user .image-quote-preview').first().boundingBox();assert.ok(historyBox.width>=100&&Math.abs(historyBox.width-historyBox.height)<1,'history quotes are larger squares');
  const beforeHistoryPreview=mutations.length;await page.locator('.user .image-quote-preview').nth(1).click();await page.locator('#imagePreviewDialog').waitFor({state:'visible'});
  assert.equal(await page.locator('#imagePreviewPosition').innerText(),'2 / 2');await page.locator('#closeImagePreview').click();
  assert.equal(mutations.length,beforeHistoryPreview);assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=window.innerWidth+1));
  await page.screenshot({path:path.join(out,'history-quotes-'+size.width+'.png')});assert.deepEqual(errors,[]);await page.close();
 }}finally{await browser.close();await new Promise(r=>host.close(r));}
});

test('authenticated quote previews ignore stale images and closed dialogs; expired images preserve drafts',async()=>{
 const host=await server(),browser=await chromium.launch({headless:true,channel:'chrome'}),page=await browser.newPage();
 let release=null,hold=false,expire=false;const errors=[],auth=[];page.on('pageerror',e=>errors.push(e.message));
 const pendingResponse=async()=>{const deadline=Date.now()+5000;while(!release&&Date.now()<deadline)await sleep(10);assert.ok(release,'held image request reached the server');const resume=release;release=null;return resume;};
 const session={authenticated:true,journeyId:'quote-preview-race',csrfToken:'local-race',principalType:'GUEST',journeyExpiresAt:new Date(Date.now()+3600000).toISOString()};
 const quotes=[0,1].map(index=>({kind:index?'OWN_PHOTO':'RESULT_IMAGE',name:index?'本人照片':'搭配图片',selector:{requestId:'source',role:'assistant',index,eventId:0},url:'/api/storefront/assets/quote-'+index+'/1'}));
 await page.addInitScript(views=>sessionStorage.setItem('storefront-image-quote:quote-preview-race',JSON.stringify(views)),quotes);
 await page.route('**/api/storefront/**',async route=>{
  const req=route.request(),p=new URL(req.url()).pathname.slice('/api/storefront'.length);let data={};
  if(p.startsWith('/assets/')){
   auth.push({headers:req.headers(),method:req.method()});
   if(hold&&p.includes('quote-0')){hold=false;await new Promise(r=>release=r);}
   await route.fulfill({status:expire?410:200,contentType:'image/svg+xml',body:image});return;
  }
  if(p==='/device')data={activated:true};else if(p==='/session'||p==='/sessions/activity')data=session;
  else if(['/timeline','/candidate-details','/photo-recognitions','/requests/active','/events'].includes(p))data=[];
  else if(p==='/person-photo')data={available:false};else if(p==='/current-conditions')data={active:false};else if(p==='/photo-drafts/latest')data=null;
  await route.fulfill({status:200,contentType:'application/json',body:JSON.stringify(data)});
 });
 try{
  await page.goto(`http://127.0.0.1:${host.address().port}/storefront/`);await page.locator('#imageQuoteDraft .image-quote-preview').nth(1).waitFor();
  await page.waitForFunction(()=>[...document.querySelectorAll('#imageQuoteDraft img')].every(n=>n.complete&&n.naturalWidth>0));
  await page.locator('#prompt').fill('保留原图，换上衣');
  await page.locator('#imageQuoteDraft .image-quote-preview').nth(1).click();await page.locator('#imagePreviewDialog').waitFor({state:'visible'});
  hold=true;await page.locator('#previousPreview').click();await page.waitForFunction(()=>document.querySelector('#imagePreviewDialog').open);
  const stale=await pendingResponse(),previousSrc=await page.locator('#imagePreviewImage').getAttribute('src');
  await page.locator('#nextPreview').click();await page.waitForFunction(old=>document.querySelector('#imagePreviewPosition').textContent==='2 / 2'&&document.querySelector('#imagePreviewImage').getAttribute('src')!==old,previousSrc);
  const currentSrc=await page.locator('#imagePreviewImage').getAttribute('src');stale();await sleep(100);
  assert.equal(await page.locator('#imagePreviewImage').getAttribute('src'),currentSrc,'late image cannot overwrite newer preview');
  hold=true;await page.locator('#previousPreview').click();const afterClose=await pendingResponse();
  await page.locator('#closeImagePreview').click();afterClose();await sleep(100);assert.equal(await page.locator('#imagePreviewDialog').isVisible(),false,'late image cannot reopen closed dialog');
  expire=true;await page.locator('#imageQuoteDraft .image-quote-preview').first().click();await page.getByText('图片暂时无法查看',{exact:true}).waitFor();
  assert.equal(await page.locator('#imageQuoteDraft .image-quote').count(),2);assert.equal(await page.locator('#prompt').inputValue(),'保留原图，换上衣');
  assert.ok(auth.length>=6);assert.ok(auth.every(a=>a.method==='GET'&&a.headers['x-storefront-csrf']==='local-race'));assert.deepEqual(errors,[]);
 }finally{release?.();await browser.close();await new Promise(r=>host.close(r));}
});
