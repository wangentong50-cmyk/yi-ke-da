// Real local storefront and a disposable device. The activation token is passed
// only in the child environment, never included in the result artifact.
const { chromium } = require('playwright');
const fs = require('node:fs');
const assert = require('node:assert/strict');
const output = process.env.STOREFRONT_EVAL_OUTPUT;
const token = process.env.STOREFRONT_EVAL_TOKEN;
const report = {caseId:'ENTRY-03', status:'RUNNING', checks:[], unassessed:[]};
function check(name, pass, actual) {report.checks.push({name,status:pass?'PASS':'FAIL',actual});assert.ok(pass,name);}
(async()=>{
 let browser,page;const errors=[];
 try {
  browser=await chromium.launch({headless:true,channel:'chrome'});
  const context=await browser.newContext({viewport:{width:1365,height:900}});
  if(process.env.STOREFRONT_EVAL_COOKIES) await context.addCookies(JSON.parse(process.env.STOREFRONT_EVAL_COOKIES));
  page=await context.newPage();
  page.on('pageerror',error=>errors.push(String(error)));
  page.on('dialog',dialog=>dialog.accept());
  await page.goto('http://127.0.0.1:8092/storefront/',{waitUntil:'domcontentloaded'});
  if(!process.env.STOREFRONT_EVAL_COOKIES){
   await page.locator('#activationToken').fill(token);
   await page.locator('#activationForm button').click();
   await page.locator('#guestButton').waitFor({state:'visible',timeout:30000});
   await page.locator('#guestButton').click();
   await page.locator('#guide').waitFor({state:'visible',timeout:30000});
   await page.locator('#guide .sidebar [data-scenario="TOPS"]').click();
   await page.locator('.candidate-select').first().waitFor({state:'visible',timeout:90000});
   await page.locator('.candidate-select').first().click();
   await page.waitForFunction(()=>!document.querySelector('#sendButton').disabled,{timeout:180000});
  } else await page.locator('#guide').waitFor({state:'visible',timeout:45000});
  const snapshot=()=>page.evaluate(async()=>{
    const sr=await fetch('/api/storefront/session');const session=await sr.json();
    const tr=await fetch('/api/storefront/timeline',{headers:{'X-Storefront-CSRF':session.csrfToken||''}});const timeline=await tr.json();
    return {session,timeline,sessionHttp:sr.status,timelineHttp:tr.status};
  });
  const before=await snapshot();
  check('选款后当前旅程和历史存在',!!before.session.journeyId && Array.isArray(before.timeline) && before.timeline.length>0,
    {sessionHttp:before.sessionHttp,sessionKeys:Object.keys(before.session),timelineHttp:before.timelineHttp,timelineArray:Array.isArray(before.timeline),timelineLength:before.timeline?.length});
  const text='这是一条评测用的未发送要求';
  await page.locator('#prompt').fill(text);
  let posted=0;page.on('request',req=>{if(req.method()==='POST' && new URL(req.url()).pathname==='/api/storefront/messages')posted++;});
  await page.reload({waitUntil:'domcontentloaded'});
  await page.locator('#guide').waitFor({state:'visible',timeout:45000});
  const after=await snapshot();
  check('刷新仍是同一旅程',before.session.journeyId===after.session.journeyId);
  const ids=items=>items.map(v=>`${v.requestId}:${v.role}`);
  check('已保存历史不丢失',ids(before.timeline).every(id=>ids(after.timeline).includes(id)));
  check('刷新未自动发送草稿',posted===0 && !after.timeline.some(v=>(v.text||'').includes(text)));
  report.unassessed.push('历史未丢失；未对选中衣物的持久化身份做独立数据库比对。');
  report.status='PARTIAL';
 } catch(error) {
  report.status=error.name==='AssertionError'?'FAIL':'ERROR_EXECUTION';report.error=String(error).slice(0,1000);
  if(page) {
   report.pageErrors=errors;
   report.bodyText=(await page.locator('body').innerText().catch(()=>'' )).slice(0,4000);
   await page.screenshot({path:require('node:path').join(require('node:path').dirname(output),'failure.png')}).catch(()=>{});
  }
 }
 finally {
  if(page) await page.evaluate(async()=>{try{const s=await(await fetch('/api/storefront/session')).json();if(s.csrfToken)await fetch('/api/storefront/sessions/logout',{method:'POST',headers:{'Content-Type':'application/json','X-Storefront-CSRF':s.csrfToken},body:'{}'});}catch{}}).catch(()=>{});
  if(browser) await browser.close();fs.writeFileSync(output,JSON.stringify({cases:[report]},null,2));console.log(report.status);
 }
})();
