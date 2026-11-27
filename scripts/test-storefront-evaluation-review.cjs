// Review document tests in isolated browsers only. These are NOT human approval or Agent evaluations.
const {test}=require('node:test'),assert=require('node:assert/strict'),fs=require('node:fs/promises'),path=require('node:path'),http=require('node:http');
const {chromium}=require('playwright');
const root=path.resolve(__dirname,'../docs/evaluation/storefront-cases-20261031'),out=path.resolve(__dirname,'../target/evaluation-review-20261031');
async function serve(){const server=http.createServer(async(req,res)=>{try{const name=decodeURIComponent(new URL(req.url,'http://local').pathname).slice(1)||'approval.html',file=path.resolve(root,name);if(!file.startsWith(root+path.sep))throw Error('outside');res.setHeader('Content-Type',file.endsWith('.js')?'application/javascript':file.endsWith('.css')?'text/css':file.endsWith('.png')?'image/png':'text/html');res.end(await fs.readFile(file));}catch{res.writeHead(404).end();}});await new Promise(r=>server.listen(0,'127.0.0.1',r));return server;}
async function exported(page,button){const event=page.waitForEvent('download');await page.locator(button).click();const download=await event;return JSON.parse(await fs.readFile(await download.path(),'utf8'));}
test('default blank review, visible-only group approval, durable edits and export never run evaluations',async()=>{
 const host=await serve(),browser=await chromium.launch({headless:true,channel:'chrome'}),page=await browser.newPage(),writes=[],errors=[];
 page.on('pageerror',e=>errors.push(e.message));page.on('request',r=>{if(r.method()!=='GET')writes.push(r.url());});
 try{
  await page.goto(`http://127.0.0.1:${host.address().port}/approval.html`);await page.locator('.case').nth(76).waitFor({state:'attached'});
  assert.equal(await page.locator('input[type=checkbox]:checked').count(),0);assert.equal(await page.locator('#exportConfirmed').isEnabled(),false);
  await page.locator('#firstWaveOnly').check();await page.locator('#family-SEARCH > summary').click();await page.locator('#family-SEARCH .family-controls button').first().click();
  assert.equal(await page.locator('.case.is-approved').count(),2,'bulk approval must not include hidden cases');
  await page.locator('[data-case="SEARCH-02"] .comment').fill('只认可全长牛仔裤，不放宽成短裤。');
  const photo=page.locator('.photo-card').first();await photo.locator('input[type=checkbox]').check();await photo.locator('input[type=text]').nth(1).fill('灰绿色全长工装裤（人工待复核示例）');
  assert.equal(await photo.locator('input[type=checkbox]').isChecked(),false,'changing labels invalidates photo signoff');
  let draft=await exported(page,'#exportDraft');assert.equal(draft.reviewStatus,'DRAFT');assert.deepEqual(draft.approvedCaseIds,['SEARCH-02','SEARCH-03']);assert.equal(draft.evaluationStarted,false);assert.equal(draft.review.photos['SYNTH-01'].approved,false);
  await page.locator('#confirmReview').check();const confirmed=await exported(page,'#exportConfirmed');assert.equal(confirmed.reviewStatus,'CONFIRMED_SELECTED_SCOPE');assert.equal(confirmed.evaluationStarted,false);assert.equal(confirmed.caseSetSha256,draft.caseSetSha256);
  await page.locator('#overallNote').fill('这只是隔离浏览器功能测试，不代表用户批准。');assert.equal(await page.locator('#confirmReview').isChecked(),false);assert.equal(await page.locator('#exportConfirmed').isEnabled(),false);
  await page.reload();await page.locator('.case').nth(76).waitFor({state:'attached'});assert.equal(await page.locator('.case.is-approved').count(),2);assert.equal(await page.locator('#overallNote').inputValue(),'这只是隔离浏览器功能测试，不代表用户批准。');
  const tampered={...draft,caseSetSha256:'another-version'};await page.locator('#importReview').setInputFiles({name:'wrong-version.json',mimeType:'application/json',buffer:Buffer.from(JSON.stringify(tampered))});await page.getByText('文件对应其他版本的用例或照片，未导入',{exact:true}).waitFor();assert.equal(await page.locator('.case.is-approved').count(),2);
  draft.review.note='恢复草稿';draft.review.confirmed=true;await page.locator('#importReview').setInputFiles({name:'valid-draft.json',mimeType:'application/json',buffer:Buffer.from(JSON.stringify(draft))});await page.getByText('已恢复审核内容，请复核后重新确认。',{exact:true}).waitFor();assert.equal(await page.locator('#confirmReview').isChecked(),false);assert.equal(await page.locator('#overallNote').inputValue(),'恢复草稿');
  assert.deepEqual(writes,[]);assert.deepEqual(errors,[]);
 }finally{await browser.close();await new Promise(r=>host.close(r));}
});
test('storage unavailable still supports draft export without inventing approval',async()=>{
 const host=await serve(),browser=await chromium.launch({headless:true,channel:'chrome'}),page=await browser.newPage();
 try{
  await page.addInitScript(()=>Object.defineProperty(window,'localStorage',{get:()=>{throw Error('storage disabled');}}));await page.goto(`http://127.0.0.1:${host.address().port}/approval.html`);
  await page.locator('.case').nth(76).waitFor({state:'attached'});await page.locator('#overallNote').fill('保存不了也应能导出。');const result=await exported(page,'#exportDraft');assert.equal(result.review.note,'保存不了也应能导出。');assert.deepEqual(result.approvedCaseIds,[]);assert.equal(result.reviewStatus,'DRAFT');assert.equal(result.evaluationStarted,false);
 }finally{await browser.close();await new Promise(r=>host.close(r));}
});
test('desktop and phone show synthetic photos and functional zoom with no page overflow',async()=>{
 const host=await serve(),browser=await chromium.launch({headless:true,channel:'chrome'});await fs.mkdir(out,{recursive:true});
 try{for(const size of [{width:1365,height:900},{width:390,height:844}]){
  const page=await browser.newPage({viewport:size});await page.goto(`http://127.0.0.1:${host.address().port}/approval.html`);await page.waitForFunction(()=>[...document.querySelectorAll('.photo-preview img')].every(i=>i.complete&&i.naturalWidth>0));
  assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1));assert.equal(await page.locator('.photo-card').count(),2);assert.equal(await page.locator('.photo-preview img').first().evaluate(i=>getComputedStyle(i).objectFit),'contain');
  if(size.width<760)assert.ok((await page.locator('aside').boundingBox()).height<90,'phone navigation stays a compact horizontal row');
  await page.getByRole('link',{name:'01 照片与标签',exact:true}).click();await page.screenshot({path:path.join(out,'review-photos-'+size.width+'.png')});
  await page.getByRole('button',{name:'放大查看 SYNTH-01',exact:true}).click();await page.locator('#photoDialog').waitFor({state:'visible'});assert.equal(await page.locator('#photoDialogImage').getAttribute('src'),'assets/synthetic-striped-top-olive-cargo.png');await page.locator('#closePhotoDialog').click();assert.equal(await page.locator('input[type=checkbox]:checked').count(),0);await page.close();
 }}finally{await browser.close();await new Promise(r=>host.close(r));}
});
