const {test}=require('node:test');
const assert=require('node:assert/strict');
const fs=require('node:fs');
const {present}=require('../src/main/resources/static/storefront/storefront-actions.js');
const reportPath=process.env.STOREFRONT_SCENARIO_REPORT||'target/storefront-scenarios-live.json';
const report=fs.existsSync(reportPath)?JSON.parse(fs.readFileSync(reportPath,'utf8')):null;
const results=(report?.cases||[]).flatMap(c=>c.trace.filter(t=>t.stage==='RESULT').map(t=>({id:c.id,...t})));
const scenarioTest=(name,fn)=>test(name,{skip:report?false:'Run the opt-in real-text scenario test first'},fn);

scenarioTest('actual model-driven workflow responses retain every distinct action in the shipped presenter',()=>{
 assert.equal(report.passed,report.total);assert.equal(report.total,45);
 for(const r of results){
  const actions=r.buttons||[],view=present(actions);
  assert.ok(view.visible.length<=3,r.id);
  assert.deepEqual(new Set([...view.visible,...view.more].map(a=>a.id)),new Set(actions.map(a=>a.id)),r.id);
 }
});
scenarioTest('actual anchor questions show all three concrete choices with identical labels',()=>{
 const questions=results.filter(r=>(r.buttons||[]).length===3&&r.buttons.every(a=>a.id.startsWith('VISUAL_APPROVE|'))&&r.text.includes('想搭'));
 assert.ok(questions.length>=18);
 for(const r of questions){assert.deepEqual(present(r.buttons).visible.map(({id,label})=>({id,label})),r.buttons,r.id);assert.ok(r.buttons.some(a=>a.label.includes('单独挑')),r.id);}
});
scenarioTest('actual pre-confirmation anchor questions never offer immediate image generation',()=>{
 for(const r of results.filter(r=>r.text.includes('想搭'))){
  assert.ok(!(r.buttons||[]).some(a=>a.id.startsWith('TRY_ON')||a.id==='MAKE_BOARD'),r.id);
 }
});
