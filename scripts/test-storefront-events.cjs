const test=require('node:test'),assert=require('node:assert/strict'),{create}=require('../src/main/resources/static/storefront/storefront-events.js');
const image={id:10,kind:'IMAGE',imageUrl:'/owned/image',text:'完成'};
function fixture(readImage){let owner='j';const shown=[],warnings=[];const ui=create({read:async c=>c<10?[image]:[],readImage,show:e=>shown.push(e),journey:()=>owner,onRetry:()=>warnings.push(1)});return {ui,shown,warnings,owner:v=>owner=v};}
test('image retrieval failure does not consume completion and next poll recovers',async()=>{let attempt=0;const f=fixture(async()=>{if(++attempt===1)throw Error('network');return 'blob:ok';});await assert.rejects(f.ui.poll());assert.equal(f.ui.cursor(),0);assert.equal(f.shown.length,0);await f.ui.poll();assert.equal(f.ui.cursor(),10);assert.equal(f.shown.length,1);await f.ui.poll();assert.equal(f.shown.length,1);});
test('missing image remains retryable and warns once',async()=>{const f=fixture(async()=>null);await assert.rejects(f.ui.poll());await assert.rejects(f.ui.poll());assert.equal(f.ui.cursor(),0);assert.equal(f.warnings.length,1);});
test('ended session cannot receive late image bytes',async()=>{let resolve;const f=fixture(()=>new Promise(r=>resolve=r));const p=f.ui.poll();await new Promise(r=>setImmediate(r));f.owner(null);resolve('blob:late');await p;assert.equal(f.shown.length,0);assert.equal(f.ui.cursor(),0);});
test('refresh reset invalidates pending old result',async()=>{let resolve;const f=fixture(()=>new Promise(r=>resolve=r));const p=f.ui.poll();await new Promise(r=>setImmediate(r));f.ui.reset();resolve('blob:late');await p;assert.equal(f.shown.length,0);assert.equal(f.ui.cursor(),0);});

test('a missing earlier image does not block a later completion or duplicate it on retry',async()=>{
 let fail=true;const shown=[];
 const batch=[image,{...image,id:11,imageUrl:'/second'}];
 const ui=create({read:async c=>batch.filter(e=>e.id>c),readImage:async url=>{if(url===image.imageUrl&&fail)throw Error('missing');return 'blob:ok';},show:e=>shown.push(e.id),journey:()=> 'j'});
 await assert.rejects(ui.poll());assert.deepEqual(shown,[11]);assert.equal(ui.cursor(),0);
 fail=false;await ui.poll();assert.deepEqual(shown,[11,10]);assert.equal(ui.cursor(),11);
 await ui.poll();assert.deepEqual(shown,[11,10]);
});
test('slow image decoding does not delay another task and reset aborts obsolete reads',async()=>{
 let resolve,signal;const shown=[];
 const ui=create({read:async()=>[image,{...image,id:11,imageUrl:'/second'}],readImage:(url,s)=>{signal=s;return url===image.imageUrl?new Promise(r=>resolve=r):Promise.resolve('blob:ok');},show:e=>shown.push(e.id),journey:()=> 'j'});
 const pending=ui.poll();await new Promise(r=>setImmediate(r));assert.deepEqual(shown,[11]);
 ui.reset();assert.equal(signal.aborted,true);resolve('blob:late');await pending;assert.deepEqual(shown,[11]);
});
function container(){const c={children:[],append(row){this.insertBefore(row,null);},insertBefore(row,before){const at=this.children.indexOf(row);if(at>=0)this.children.splice(at,1);const target=before?this.children.indexOf(before):this.children.length;assert.ok(target>=0);this.children.splice(target,0,row);row.parent=this;}};return c;}
function row(name){return {name,get nextSibling(){const n=this.parent?.children.indexOf(this);return n>=0?this.parent.children[n+1]||null:null;}};}
const {place}=require('../src/main/resources/static/storefront/storefront-events.js');
test('results from two tasks attach to their own earlier turns despite reverse completion',()=>{
 const c=container();place(c,row('request A'),{requestId:'a'});place(c,row('request B'),{requestId:'b'});place(c,row('later chat'));
 place(c,row('result B'),{requestId:'b',eventId:12});place(c,row('result A'),{requestId:'a',eventId:13});
 assert.deepEqual(c.children.map(n=>n.name),['request A','result A','request B','result B','later chat']);
 assert.equal(place(c,row('duplicate A'),{requestId:'a',eventId:13}),false);
});
test('late initiating reply rehomes pending progress and image in stable event order',()=>{
 const c=container();place(c,row('result'),{requestId:'a',eventId:11});place(c,row('progress'),{requestId:'a',eventId:10});place(c,row('other chat'));
 place(c,row('request A'),{requestId:'a'});
 assert.deepEqual(c.children.map(n=>n.name),['other chat','request A','progress','result']);
});
