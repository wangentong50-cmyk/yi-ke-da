// Real storefront rendering/dispatch, isolated local API fixtures. No model/paid calls.
const {test}=require('node:test'),assert=require('node:assert/strict');
const fs=require('node:fs/promises'),path=require('node:path'),http=require('node:http');
const {chromium}=require('playwright');
const root=path.resolve(__dirname,'../src/main/resources/static/storefront');
test('quote choices survive refresh and resume the original reference, not the current selection',async()=>{
 const server=http.createServer(async(req,res)=>{try{
  const name=decodeURIComponent(new URL(req.url,'http://localhost').pathname).replace(/^\/storefront\/?/,'')||'index.html',file=path.resolve(root,name);
  if(!file.startsWith(root+path.sep))throw Error('outside');
  res.setHeader('Content-Type',file.endsWith('.js')?'application/javascript':file.endsWith('.css')?'text/css':'text/html');res.end(await fs.readFile(file));
 }catch{res.writeHead(404).end();}});
 await new Promise(r=>server.listen(0,'127.0.0.1',r));
 const browser=await chromium.launch({headless:true,channel:'chrome'}),page=await browser.newPage(),submitted=[],prepared=[],errors=[];
 page.on('pageerror',e=>errors.push(e.message));
 const session={authenticated:true,journeyId:'quote-choice-fixture',csrfToken:'test-only',principalType:'GUEST',journeyExpiresAt:new Date(Date.now()+3600000).toISOString()};
 const original='33333333-3333-4333-8333-333333333333',request='44444444-4444-4444-8444-444444444444';
 const choices=[{id:`QUOTE_CHOOSE|${original}|1`,label:'选图1：灰色牛仔裤'},{id:`QUOTE_CHOOSE|${original}|2`,label:'选图2：深灰色休闲裤'}];
 await page.route('**/api/storefront/**',async route=>{
  const req=route.request(),p=new URL(req.url()).pathname.slice('/api/storefront'.length);let data={};
  if(p==='/device')data={activated:true};else if(p==='/session'||p==='/sessions/activity')data=session;
  else if(p==='/timeline')data=[{role:'assistant',requestId:original,text:'请选择要用的裤子，其他要求会保留。',attachments:[],actions:choices}];
  else if(['/events','/requests/active','/candidate-details','/photo-recognitions'].includes(p))data=[];
  else if(p==='/person-photo')data={available:false};else if(p==='/current-conditions')data={active:false};else if(p==='/photo-drafts/latest')data=null;
  else if(p==='/actions/prepare'){prepared.push(req.postDataJSON());data={contextToken:'unrelated-current-outfit'};}
  else if(p==='/actions/workflow'){submitted.push(req.postDataJSON());data={requestId:request,state:'QUEUED'};}
  else if(p==='/requests/'+request)data={state:'COMPLETE',httpStatus:200,response:{accepted:true,message:'继续原要求',reply:{kind:'TEXT',text:'已保留图2的裤子，继续原要求。',attachments:[],actions:[]},actions:[]}};
  await route.fulfill({status:200,contentType:'application/json',body:JSON.stringify(data)});
 });
 try{
  await page.goto(`http://127.0.0.1:${server.address().port}/storefront/`);await page.getByRole('button',{name:'选图2：深灰色休闲裤',exact:true}).waitFor();
  await page.reload();await page.getByRole('button',{name:'选图1：灰色牛仔裤',exact:true}).waitFor();
  await page.getByRole('button',{name:'选图2：深灰色休闲裤',exact:true}).click();
  await page.getByText('已保留图2的裤子，继续原要求。',{exact:true}).waitFor();
  assert.deepEqual(submitted,[{actionId:choices[1].id,sourceRequestId:original}]);assert.deepEqual(prepared,[]);assert.deepEqual(errors,[]);
 }finally{await browser.close();await new Promise(r=>server.close(r));}
});
