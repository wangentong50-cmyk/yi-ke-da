const test=require('node:test'),assert=require('node:assert/strict');
const {create}=require('../src/main/resources/static/storefront/storefront-board.js');
function fixture(){let value={},owner='j',busy=false,read=async()=>value;const shown=[];
 return {ui:create({read:()=>read(),show:v=>shown.push(v),journey:()=>owner,busy:()=>busy}),shown,
 value:v=>value=v,owner:v=>owner=v,busy:v=>busy=v,read:v=>read=v};}
test('waiting leaves interaction free and final board appears once',async()=>{const f=fixture();f.ui.selected('a:board');
 f.value({requestId:'a:board',state:'QUEUED'});await f.ui.poll();assert.equal(f.shown.length,0);
 f.value({requestId:'a:board',state:'COMPLETE',response:{message:'ready'}});await f.ui.poll();await f.ui.poll();assert.equal(f.shown.length,1);});
test('late old response cannot appear after a new selection',async()=>{const f=fixture();let resolve;
 f.ui.selected('a:board');f.read(()=>new Promise(r=>resolve=r));const old=f.ui.poll();f.ui.selecting();f.ui.selected('b:board');
 resolve({requestId:'a:board',state:'COMPLETE',response:{message:'old'}});await old;assert.equal(f.shown.length,0);
 f.read(async()=>({requestId:'b:board',state:'COMPLETE',response:{message:'new'}}));await f.ui.poll();assert.equal(f.shown[0].message,'new');});
test('ending journey and superseded results suppress delivery',async()=>{const f=fixture();f.ui.selected('a:board');f.value({requestId:'a:board',state:'COMPLETE',response:{superseded:true}});await f.ui.poll();assert.equal(f.shown.length,0);
 f.ui.selected('b:board');let resolve;f.read(()=>new Promise(r=>resolve=r));const pending=f.ui.poll();f.owner(null);resolve({requestId:'b:board',state:'COMPLETE',response:{message:'late'}});await pending;assert.equal(f.shown.length,0);});
test('reload resumes pending and does not duplicate persisted complete history',async()=>{const f=fixture();f.value({requestId:'a:board',state:'COMPLETE',response:{message:'history'}});await f.ui.restore();await f.ui.poll();assert.equal(f.shown.length,0);
 f.value({requestId:'b:board',state:'QUEUED'});await f.ui.restore();f.value({requestId:'b:board',state:'COMPLETE',response:{message:'ready'}});await f.ui.poll();assert.equal(f.shown.length,1);});
test('busy foreground actions delay background display',async()=>{const f=fixture();f.ui.selected('a:board');f.value({requestId:'a:board',state:'COMPLETE',response:{message:'ready'}});f.busy(true);await f.ui.poll();assert.equal(f.shown.length,0);f.busy(false);await f.ui.poll();assert.equal(f.shown.length,1);});
test('rejected replacement resumes the retained selection instead of dropping its board',async()=>{const f=fixture();f.ui.selected('a:board');f.ui.selecting();f.ui.resume();f.value({requestId:'a:board',state:'COMPLETE',response:{message:'retained'}});await f.ui.poll();assert.equal(f.shown[0].message,'retained');});
