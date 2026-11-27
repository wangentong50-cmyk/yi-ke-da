// Receives an isolated validation session over stdin; never prints cookies or tokens.
const fs=require('node:fs'),path=require('node:path'),assert=require('node:assert/strict');
const {chromium}=require('../target/browser-probe/node_modules/playwright');
(async()=>{
 const input=JSON.parse(fs.readFileSync(0,'utf8')),out=input.out;
 const executable='C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe';
 const browser=await chromium.launch({headless:true,executablePath:executable});
 try{
  const context=await browser.newContext({viewport:{width:1280,height:900}});await context.addCookies(input.cookies);
  const page=await context.newPage(),errors=[];page.on('pageerror',error=>errors.push(error.message));
  await page.addInitScript(()=>{class Recognition{constructor(){window.probeRecognition=this;}start(){this.onresult?.({results:Object.assign([[{transcript:'白色上衣配深色裤子'}]],{length:1})});}stop(){this.onend?.();}abort(){}}
   Object.defineProperty(window,'SpeechRecognition',{value:Recognition,configurable:true});});
  await page.route('**/api/storefront/speech/status',r=>r.fulfill({json:{available:false}}));
  await page.goto('http://127.0.0.1:8092/storefront/',{waitUntil:'networkidle'});
  await page.locator('#messages').waitFor({state:'visible'});
  await page.waitForFunction(()=>document.querySelectorAll('.outfit-card .candidate-select').length>0,{timeout:30000});
  const cards=await page.locator('.outfit-card').count(),buttons=await page.locator('.outfit-card .candidate-select').allTextContents();
  assert(cards>0);assert.equal(cards,buttons.length);assert(buttons.every(t=>t==='选这套'));
  await page.locator('#voiceButton').click();await page.waitForFunction(()=>window.probeRecognition);
  await page.locator('#voiceButton').click();await page.waitForTimeout(100);
  assert.equal(await page.locator('#toast.show').count(),0,'Voice success must not use the black overlay');
  assert.match(await page.locator('#voiceStatus').textContent(),/已转成文字/);
  await page.waitForTimeout(1500);assert(await page.locator('.voice-status').isHidden());
  const prompt=page.locator('#prompt');await prompt.fill('请保持已选的衣服\n'.repeat(18));
  const height=await prompt.evaluate(n=>n.getBoundingClientRect().height);assert(height>60&&height<=185);
  await prompt.fill('');await page.screenshot({path:path.join(out,'storefront-desktop.png'),fullPage:false});
  await page.setViewportSize({width:390,height:844});await page.screenshot({path:path.join(out,'storefront-mobile.png'),fullPage:false});
  assert.deepEqual(errors,[]);process.stdout.write(JSON.stringify({cards,buttons:buttons.length,voiceInline:true,voiceDismissed:true,composerHeight:height,consoleErrors:errors}));
 }finally{await browser.close();}
})().catch(error=>{process.stderr.write(error.stack);process.exitCode=1;});
