const {test}=require('node:test'),assert=require('node:assert/strict');
const Guard=require('../src/main/resources/static/storefront/storefront-action-guard.js');
const delayed=()=>{let resolve;return {promise:new Promise(r=>resolve=r),resolve:v=>resolve(v)};};
function fixture(preview={confirmationRequired:false,contextToken:'token'}){
 let owner='journey',calls=[],confirmations=[],answer=true;
 const guard=Guard.create({read:async body=>{calls.push(body);return preview;},confirm:async p=>{confirmations.push(p);return answer;},journey:()=>owner});
 return {guard,calls,confirmations,owner:v=>owner=v,answer:v=>answer=v};
}
test('current target includes owned source and approval, without opening confirmation',async()=>{
 const f=fixture();assert.deepEqual(await f.guard.prepare('TRY_ON','source'),{actionId:'TRY_ON',sourceRequestId:'source',contextToken:'token',confirmHistorical:false});
 assert.deepEqual(f.calls,[{actionId:'TRY_ON',sourceRequestId:'source'}]);assert.equal(f.confirmations.length,0);
});
test('historical actions confirm their source before returning any executable payload',async()=>{
 for(const id of ['TRY_ON','TRY_ON_PHOTO','DISLIKE','MORE_OPTIONS','BACK_TO_CANDIDATES','TRY_ON_SINGLE']){
  const f=fixture({confirmationRequired:true,summary:'黑上衣 + 灰裤子',contextToken:'old'});
  assert.equal((await f.guard.prepare(id,'original')).confirmHistorical,true);assert.equal(f.confirmations[0].summary,'黑上衣 + 灰裤子');
 }
});
test('cancel sends no workflow payload',async()=>{const f=fixture({confirmationRequired:true});f.answer(false);assert.equal(await f.guard.prepare('DISLIKE','old'),null);});
test('missing source fails before any API, rather than sending an incomplete action',async()=>{const f=fixture();await assert.rejects(f.guard.prepare('TRY_ON',''),/缺少/);assert.equal(f.calls.length,0);});
test('version-bound actions retain their own existing validation',async()=>{const f=fixture();assert.deepEqual(await f.guard.prepare('VISUAL_APPROVE|version|1',''),{actionId:'VISUAL_APPROVE|version|1'});assert.equal(f.calls.length,0);});
test('garment-task continuation keeps the exact source without preparing an unrelated current selection',async()=>{for(const kind of ['GARMENT_MORE','GARMENT_REVIEW','GARMENT_RETRY','MESSAGE_RETRY','QUOTE_CHOOSE']){const f=fixture();const action=kind+'|original-request'+(kind==='MESSAGE_RETRY'?'':'|2');assert.deepEqual(await f.guard.prepare(action,'original-request'),{actionId:action,sourceRequestId:'original-request'});assert.equal(f.calls.length,0);}});
test('double click while preparation is pending cannot create another approval',async()=>{
 const d=delayed();let calls=0;const guard=Guard.create({read:()=>{calls++;return d.promise;},confirm:async()=>true,journey:()=>1});
 const first=guard.prepare('TRY_ON','old');assert.equal(await guard.prepare('TRY_ON','old'),null);d.resolve({contextToken:'one'});assert.equal((await first).contextToken,'one');assert.equal(calls,1);
});
test('journey change while preparing discards the result',async()=>{
 const d=delayed();let owner=1;const guard=Guard.create({read:()=>d.promise,confirm:async()=>true,journey:()=>owner});
 const first=guard.prepare('TRY_ON','old');owner=2;d.resolve({contextToken:'old'});assert.equal(await first,null);
});
test('session reset while confirmation is open discards approval',async()=>{
 const d=delayed();const guard=Guard.create({read:async()=>({confirmationRequired:true,contextToken:'old'}),confirm:()=>d.promise,journey:()=>1});
 const first=guard.prepare('TRY_ON','old');await Promise.resolve();guard.reset();d.resolve(true);assert.equal(await first,null);
});
test('network failure does not leave controls locked',async()=>{
 let fail=true;const guard=Guard.create({read:async()=>{if(fail)throw Error('offline');return {contextToken:'fresh'};},confirm:async()=>true,journey:()=>1});
 await assert.rejects(guard.prepare('TRY_ON','old'),/offline/);fail=false;assert.equal((await guard.prepare('TRY_ON','old')).contextToken,'fresh');
});
