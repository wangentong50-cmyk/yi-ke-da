// Real app JavaScript, simulated versioned API/HTML. No customer session or supplier calls.
const {test}=require('node:test'),assert=require('node:assert/strict');
const fs=require('node:fs/promises'),path=require('node:path'),http=require('node:http');
const {chromium}=require('playwright');
const root=path.resolve(__dirname,'../src/main/resources/static/storefront');
test('live-version notice preserves unsent text and selected conversation across explicit reload',async()=>{
 const html=await fs.readFile(path.join(root,'index.html'),'utf8'),initialVersion=html.match(/\/storefront\/storefront\.js\?v=([^"&\s]+)/)[1];
 let version=initialVersion;
 const server=http.createServer(async(req,res)=>{try{
  const name=decodeURIComponent(new URL(req.url,'http://localhost').pathname).replace(/^\/storefront\/?/,'')||'index.html',file=path.resolve(root,name);
  if(!file.startsWith(root+path.sep)){res.writeHead(404).end();return;}
  res.setHeader('Content-Type',file.endsWith('.js')?'application/javascript':file.endsWith('.css')?'text/css':'text/html');
  let body=await fs.readFile(file);if(name==='index.html')body=Buffer.from(body.toString().replace('/storefront/storefront.js?v='+initialVersion,'/storefront/storefront.js?v='+version));res.end(body);
 }catch{res.writeHead(404).end();}});
 await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));let browser;
 try{
  browser=await chromium.launch({headless:true,channel:'chrome'});
  for(const viewport of [{width:1365,height:900},{width:390,height:844}]){
   version=initialVersion;const page=await browser.newPage({viewport}),errors=[];let submissions=0;
   page.on('pageerror',e=>errors.push(e.message));
   const session={authenticated:true,journeyId:'same-owned-journey',csrfToken:'local',principalType:'GUEST',journeyExpiresAt:new Date(Date.now()+3600000).toISOString()};
   await page.route('**/api/storefront/**',async route=>{
    const p=new URL(route.request().url()).pathname.slice('/api/storefront'.length);let data={};
    if(p==='/device')data={activated:true,storeName:'页面升级测试'};
    else if(p==='/session'||p==='/sessions/activity')data=session;
    else if(p==='/timeline')data=[{role:'assistant',requestId:'selected-original',text:'这件上衣已经选好，原对话保留',actions:[{id:'FIND_COMPANION',label:'继续搭配另一件'}]}];
    else if(['/candidate-details','/photo-recognitions','/requests/active','/events'].includes(p))data=[];
    else if(p==='/person-photo')data={available:false};
    else if(p==='/current-conditions')data={active:false};
    else if(p.includes('/photo-consent'))data={granted:true,consentVersion:'local'};
    else if(p==='/photo-drafts/latest')data=null;
    else if(p==='/actions/prepare')data={confirmationRequired:false,contextToken:'fixture'};
    else if(p==='/actions/workflow'){
     submissions++;await route.fulfill({status:409,contentType:'application/json',headers:{'X-Storefront-UI-Version':version},body:JSON.stringify({code:'CLIENT_REFRESH_REQUIRED',message:'页面已更新，请刷新页面后继续；已选衣服、照片和对话会保留。'})});return;
    }
    await route.fulfill({status:200,contentType:'application/json',headers:{'X-Storefront-UI-Version':version},body:JSON.stringify(data)});
   });
   await page.goto(`http://127.0.0.1:${server.address().port}/storefront/`);
   await page.getByText('这件上衣已经选好，原对话保留',{exact:true}).waitFor();assert.equal(await page.locator('#pageUpdate').isVisible(),false);
   const text='给这件上衣找浅蓝色裤子，还没有发送';await page.locator('#prompt').fill(text);
   version='future-version-'+viewport.width;
   await page.locator('#pageUpdate').waitFor({state:'visible'});assert.equal(await page.locator('#prompt').inputValue?.().catch(()=>null)??await page.locator('#prompt').evaluate(e=>e.value),text);
   assert.equal(submissions,0);await page.locator('#updatePageButton').click();
   await page.getByText('这件上衣已经选好，原对话保留',{exact:true}).waitFor();
   await page.waitForFunction(expected=>document.querySelector('#prompt').value===expected,text);
   assert.equal(await page.locator('#pageUpdate').isVisible(),false);assert.equal(submissions,0);
   assert.equal(await page.locator('#messages > .message').count(),1);
   // A future protocol mismatch offers a visible recovery control, without an endless chat error loop.
   await page.getByRole('button',{name:'继续搭配另一件',exact:true}).click();await page.locator('#pageUpdate').waitFor({state:'visible'});
   assert.equal(submissions,1);assert.equal(await page.locator('#messages .message.assistant').count(),1);
   assert.equal(await page.locator('#prompt').evaluate(e=>e.value),text);assert.deepEqual(errors,[]);
   console.log(`PASS ${viewport.width}x${viewport.height}: version notice, explicit update, same-journey draft restore, original conversation and upgrade-required recovery`);
   await page.close();
  }
 }finally{await browser?.close();await new Promise(resolve=>server.close(resolve));}
});
