const {test} = require('node:test');
const assert = require('node:assert/strict');
const {create} = require('../src/main/resources/static/storefront/storefront-session.js');
test('the published journeyExpiresAt field keeps a newly entered experience active',async()=>{
  let time=1000;const expired=[];
  const view={authenticated:true,journeyId:'entered',journeyExpiresAt:new Date(1801000).toISOString()};
  const engine=create({now:()=>time,read:async()=>view,onExpire:r=>expired.push(r)});
  engine.start(view);
  for(let i=0;i<4;i++){time+=5000;await engine.tick();}
  assert.deepEqual(expired,[]);
});
test('bad expiry metadata does not log out an authenticated customer',async()=>{
  let actual={authenticated:true,journeyId:'j',journeyExpiresAt:'invalid'};const expired=[];
  const engine=create({now:()=>1000,read:async()=>actual,onExpire:r=>expired.push(r)});
  engine.start(actual);await engine.tick();await engine.confirm();assert.deepEqual(expired,[]);
  actual={authenticated:false};await engine.tick();assert.deepEqual(expired,['IDLE']);
});
test('canonical journey expiry wins over an unrelated expired legacy field',async()=>{
  const expired=[];const actual={authenticated:true,journeyId:'j',journeyExpiresAt:new Date(10000).toISOString(),expiresAt:new Date(0).toISOString()};
  const engine=create({now:()=>1000,read:async()=>actual,onExpire:r=>expired.push(r)});
  engine.start(actual);await engine.confirm();assert.deepEqual(expired,[]);
});
function fixture() {
  let time=100000, view={authenticated:true,journeyId:'j',journeyExpiresAt:new Date(time+120000).toISOString()}, busy=false;
  const renewals=[],warnings=[],expired=[];
  const engine=create({now:()=>time,processing:()=>busy,read:async()=>view,
    renew:async(j,processing)=>{renewals.push({j,processing});view={...view,journeyExpiresAt:new Date(time+120000).toISOString()};return view;},
    onWarning:n=>warnings.push(n),onExpire:reason=>expired.push(reason)});
  engine.start(view);
  return {engine,renewals,warnings,expired,advance:n=>time+=n,busy:b=>busy=b,setView:v=>view=v};
}
test('unattended polling does not renew; warns and expires',async()=>{
  const f=fixture();await f.engine.tick();f.advance(61000);await f.engine.tick();assert.equal(f.warnings.at(-1),59);
  f.advance(60000);await f.engine.tick();assert.equal(f.renewals.length,0);assert.deepEqual(f.expired,['IDLE']);
});
test('real interaction extends the deadline beyond the original cutoff',async()=>{
  const f=fixture();f.advance(90000);f.engine.presence();await f.engine.tick();f.advance(40000);await f.engine.tick();
  assert.equal(f.renewals.length,1);assert.equal(f.renewals[0].processing,false);assert.equal(f.expired.length,0);
});
test('waiting for a task renews as processing, without treating polling as input',async()=>{
  const f=fixture();f.busy(true);f.advance(90000);await f.engine.tick();assert.equal(f.renewals[0].processing,true);
  f.busy(false);f.advance(121000);await f.engine.tick();assert.deepEqual(f.expired,['IDLE']);
});
test('continue button force-renews even within heartbeat throttle',async()=>{
  const f=fixture();await f.engine.touch();f.advance(1000);await f.engine.touch();assert.equal(f.renewals.length,2);
});
test('a permission failure with valid session must not eject the customer',async()=>{
  const f=fixture();await f.engine.confirm();assert.equal(f.expired.length,0);
});
test('network outages are not logout evidence',async()=>{
  let expired=false;const engine=create({now:()=>2000,renew:async()=>{throw Error('offline');},read:async()=>{throw Error('offline');},onExpire:()=>expired=true});
  engine.start({authenticated:true,journeyId:'j',journeyExpiresAt:new Date(1000).toISOString()});await engine.tick();assert.equal(expired,false);
});
test('another tab renewal is checked before expiring a stale local deadline',async()=>{
  const f=fixture();f.advance(121000);f.setView({authenticated:true,journeyId:'j',journeyExpiresAt:new Date(500000).toISOString()});
  await f.engine.tick();assert.equal(f.expired.length,0);
});
test('another customer is never adopted or logged out by the old tab',async()=>{
  const f=fixture();f.setView({authenticated:true,journeyId:'new-customer',journeyExpiresAt:new Date(500000).toISOString()});
  await f.engine.confirm();assert.deepEqual(f.expired,['REPLACED']);assert.equal(f.renewals.length,0);
});
test('a late renewal response cannot restore an ended session',async()=>{
  let finish,updated=0;const engine=create({now:()=>1000,read:async()=>({authenticated:false}),
    renew:()=>new Promise(resolve=>finish=resolve),onUpdate:()=>updated++});
  engine.start({authenticated:true,journeyId:'old',journeyExpiresAt:new Date(2000).toISOString()});const p=engine.touch();engine.stop();
  finish({authenticated:true,journeyId:'old',journeyExpiresAt:new Date(10000).toISOString()});await p;assert.equal(updated,0);
});
