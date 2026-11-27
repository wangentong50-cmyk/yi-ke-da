const {test}=require('node:test'),assert=require('node:assert/strict');
const Update=require('../src/main/resources/static/storefront/storefront-update.js');
function fixture(){
 let notices=0,reloads=0,clock=1000,draft={journey:'one',text:'浅蓝色的裤子',files:0,blocked:false};const values=new Map();
 const storage={getItem:k=>values.get(k)||null,setItem:(k,v)=>values.set(k,v),removeItem:k=>values.delete(k)};
 const ui=Update.create({version:'v1',notice:()=>notices++,snapshot:()=>draft,reload:()=>reloads++,storage,now:()=>clock});
 return {ui,values,storage,draft,counts:()=>({notices,reloads}),clock:v=>clock=v};
}
test('same or absent version does not interrupt current workflow',()=>{const f=fixture();f.ui.observe('v1');f.ui.observe(null);assert.deepEqual(f.counts(),{notices:0,reloads:0});});
test('new version shows one notice and never reloads or replays an action automatically',()=>{const f=fixture();f.ui.observe('v2');f.ui.observe('v2');f.ui.observe('v3');assert.deepEqual(f.counts(),{notices:1,reloads:0});});
test('explicit update preserves same-journey input once',()=>{const f=fixture();assert.equal(f.ui.refresh(),'');assert.equal(f.counts().reloads,1);assert.equal(f.ui.restore('one'),'浅蓝色的裤子');assert.equal(f.ui.restore('one'),'');assert.equal(f.values.size,0);});
test('saved input cannot appear in another guest or journey',()=>{const f=fixture();f.ui.refresh();assert.equal(f.ui.restore('two'),'');assert.equal(f.values.size,0);});
test('expired, malformed or future-dated drafts are discarded',()=>{const f=fixture();f.ui.refresh();f.clock(302000);assert.equal(f.ui.restore('one'),'');f.clock(1000);f.ui.refresh();f.clock(999);assert.equal(f.ui.restore('one'),'');f.values.set('storefront-pending-update-draft','invalid-json');assert.equal(f.ui.restore('one'),'');});
test('recording, active request, photo draft or confirmation prevents refreshing',()=>{const f=fixture();f.draft.blocked=true;assert.match(f.ui.refresh(),/当前步骤/);assert.equal(f.counts().reloads,0);assert.equal(f.draft.text,'浅蓝色的裤子');});
test('pending upload is never discarded by update',()=>{const f=fixture();f.draft.files=1;assert.match(f.ui.refresh(),/照片/);assert.equal(f.counts().reloads,0);});
test('storage unavailable with typed input prevents destructive refresh',()=>{let reloads=0;const f=fixture();const ui=Update.create({version:'v1',notice:()=>{},snapshot:()=>f.draft,reload:()=>reloads++,storage:{removeItem(){throw Error('blocked');}}});assert.match(ui.refresh(),/保留输入/);assert.equal(reloads,0);});
test('empty draft can refresh even when browser storage is disabled',()=>{let reloads=0;const ui=Update.create({version:'v1',notice:()=>{},snapshot:()=>({journey:'one',text:'',files:0,blocked:false}),reload:()=>reloads++,storage:{removeItem(){throw Error('blocked');}}});assert.equal(ui.refresh(),'');assert.equal(reloads,1);});
test('explicit upgrade-required response shows the same recovery notice',()=>{const f=fixture();f.ui.require();f.ui.require();assert.deepEqual(f.counts(),{notices:1,reloads:0});});
