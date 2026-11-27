// Actual storefront UI, simulated local API. No model or paid image requests.
const {test}=require('node:test'),assert=require('node:assert/strict');
const fs=require('node:fs/promises'),path=require('node:path'),http=require('node:http');
const {chromium}=require('playwright');
const root=path.resolve(__dirname,'../../src/main/resources/static/storefront');
const out=path.resolve(__dirname,'../../target/storefront-evaluation-continuation-20261031/UI-01-browser');
const sleep=ms=>new Promise(r=>setTimeout(r,ms));
const image='<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 300 400"><rect width="300" height="400" fill="white"/><path d="M92 50L123 35Q150 60 177 35L208 50L268 115L225 150L200 128V360H100V128L75 150L32 115Z" fill="#7193a1" stroke="#486572" stroke-width="3"/><path d="M123 35Q150 90 177 35M150 80V360" fill="none" stroke="white" stroke-width="3"/></svg>';
const pantsImage='<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 300 400"><rect width="300" height="400" fill="white"/><path d="M80 35H220L235 365H165L150 165L135 365H65Z" fill="#969997" stroke="#6e7371" stroke-width="3"/><path d="M80 60H220M150 62V165M91 70V115H120M209 70V115H180" fill="none" stroke="white" stroke-width="3"/></svg>';
async function server(){const value=http.createServer(async(req,res)=>{try{
 const name=decodeURIComponent(new URL(req.url,'http://localhost').pathname).replace(/^\/storefront\/?/,'')||'index.html',file=path.resolve(root,name);
 if(!file.startsWith(root+path.sep))throw Error('outside');
 res.setHeader('Content-Type',file.endsWith('.js')?'application/javascript':file.endsWith('.css')?'text/css':'text/html');res.end(await fs.readFile(file));
 }catch{res.writeHead(404).end();}});await new Promise(r=>value.listen(0,'127.0.0.1',r));return value;}
test('UI-01 one continuous four-reference episode on desktop and mobile (simulated API)',async()=>{
 const host=await server(),browser=await chromium.launch({headless:true,channel:'chrome'});await fs.mkdir(out,{recursive:true});
 const report={executionMode:'ACTUAL_UI_SIMULATED_API',caseId:'UI-01',viewports:[],sourceBusinessChanges:false};
 try{for(const size of [{width:1365,height:900},{width:390,height:844}]){
  const page=await browser.newPage({viewport:size}),errors=[],sent=[];page.on('pageerror',e=>errors.push(e.message));let fail=true;
  const session={authenticated:true,journeyId:'continued-ui-'+size.width,csrfToken:'local',principalType:'GUEST',journeyExpiresAt:new Date(Date.now()+3600000).toISOString()};
  const timeline=[{role:'assistant',requestId:'items',text:'五件测试商品',attachments:[0,1,2,3,4].map(n=>({mediaType:'image/svg+xml',dataUrl:'/api/storefront/assets/item-'+n+'/1',name:'商品'+(n+1),selectionRank:n+1,selectionAction:{type:'CATALOG_CANDIDATE',candidateId:'item-'+n}})),actions:[]}];
  await page.route('**/api/storefront/**',async route=>{
   const req=route.request(),p=new URL(req.url()).pathname.slice('/api/storefront'.length);let data={};
   if(p.startsWith('/assets/'))return route.fulfill({status:200,contentType:'image/svg+xml',body:p.includes('item-3')?pantsImage:image});
   if(p==='/device')data={activated:true,storeName:'引用评测'};
   else if(p==='/session'||p==='/sessions/activity')data=session;
   else if(p==='/timeline')data=timeline;
   else if(['/candidate-details','/photo-recognitions','/requests/active','/events'].includes(p))data=[];
   else if(p==='/person-photo')data={available:false,readyForTryOn:false};
   else if(p==='/current-conditions')data={active:false};
   else if(p==='/recommendation-context')data={summary:''};
   else if(p.includes('/photo-consent'))data={granted:true,consentVersion:'local'};
   else if(p==='/photo-drafts/latest')data=null;
   else if(p==='/image-quotes/prepare'){const s=req.postDataJSON();await sleep([300,200,100,10,10][s.index]);data={selector:s,kind:'CATALOG_ITEM',name:'商品'+(s.index+1),url:'/api/storefront/assets/item-'+s.index+'/1'};}
   else if(p==='/messages'){
    const raw=req.postDataBuffer().toString('utf8'),field=n=>raw.match(new RegExp('name="'+n+'"\\r\\n\\r\\n([\\s\\S]*?)\\r\\n--'))?.[1];
    const quotes=JSON.parse(field('imageQuotes'));sent.push({text:field('text'),quotes});
    if(fail){fail=false;return route.fulfill({status:503,contentType:'application/json',body:JSON.stringify({message:'评测模拟发送失败'})});}
    const requestId=req.headers()['x-storefront-request-id'];timeline.push({role:'user',requestId,text:field('text'),attachments:[],actions:[],quotes:quotes.map(s=>({selector:s,kind:'CATALOG_ITEM',name:'商品'+(s.index+1),url:'/api/storefront/assets/item-'+s.index+'/1'}))});
    data={requestId,state:'COMPLETE',httpStatus:200,response:{kind:'TEXT',text:'已收到四张引用',attachments:[],actions:[]}};
   }
   await route.fulfill({status:200,contentType:'application/json',body:JSON.stringify(data)});
  });
  await page.goto(`http://127.0.0.1:${host.address().port}/storefront/`);await page.locator('.quote-image-button').nth(4).waitFor();
  for(let n=0;n<4;n++)await page.locator('.quote-image-button').nth(n).click();
  const ready=()=>page.waitForFunction(()=>document.querySelectorAll('#imageQuoteDraft .image-quote-name').length===4&&![...document.querySelectorAll('#imageQuoteDraft .image-quote-name')].some(n=>n.textContent==='正在引用…'));
  await ready();assert.deepEqual(await page.locator('#imageQuoteDraft .image-quote-name').allTextContents(),['商品1','商品2','商品3','商品4']);
  await page.locator('.quote-image-button').nth(0).click();await page.locator('.quote-image-button').nth(4).click();assert.equal(await page.locator('#imageQuoteDraft .image-quote').count(),4);
  await page.locator('#imageQuoteDraft .image-quote-remove').nth(1).click();await page.locator('.quote-image-button').nth(4).click();await ready();
  assert.deepEqual(await page.locator('#imageQuoteDraft .image-quote-name').allTextContents(),['商品1','商品3','商品4','商品5']);
  const text='只使用图1上衣和图3裤子，另两张作参考，不试穿';await page.locator('#prompt').fill(text);await page.locator('#sendButton').click();
  await page.getByText('评测模拟发送失败',{exact:true}).waitFor();assert.equal(await page.locator('#prompt').inputValue(),text);assert.equal(await page.locator('#imageQuoteDraft .image-quote').count(),4);
  await page.reload();await page.locator('#imageQuoteDraft .image-quote').nth(3).waitFor();
  assert.deepEqual(await page.locator('#imageQuoteDraft .image-quote-name').allTextContents(),['商品1','商品3','商品4','商品5']);
  await page.locator('#prompt').fill(text);await page.locator('#sendButton').click();await page.getByText('已收到四张引用',{exact:true}).waitFor();
  assert.equal(sent.length,2);for(const s of sent){assert.equal(s.text,text);assert.deepEqual(s.quotes.map(q=>q.index),[0,2,3,4]);}
  await page.reload();await page.locator('.user .message-quote-list .image-quote').nth(3).waitFor();
  assert.deepEqual(await page.locator('.user .message-quote-list .image-quote-name').allTextContents(),['商品1','商品3','商品4','商品5']);
  assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=window.innerWidth+1));assert.deepEqual(errors,[]);
  await page.screenshot({path:path.join(out,'history-'+size.width+'.png')});report.viewports.push({size,status:'PASS',sentCount:sent.length,selectorOrder:[0,2,3,4]});await page.close();
 }}catch(error){report.error=error.stack;throw error;}finally{await fs.writeFile(path.join(out,'report.json'),JSON.stringify(report,null,2));await browser.close();await new Promise(r=>host.close(r));}
});
