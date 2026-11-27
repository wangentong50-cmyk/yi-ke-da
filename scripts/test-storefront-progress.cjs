const test=require('node:test'),assert=require('node:assert/strict'),progress=require('../src/main/resources/static/storefront/storefront-progress.js');
test('progress names each real phase without implying task success',()=>{assert.match(progress.label('PHOTO_REVIEW'),/复核/);assert.match(progress.label('CANDIDATES_READY'),/整理/);assert.match(progress.label('STYLING'),/配色/);});
test('preview permits only bounded local image data',()=>{assert.equal(progress.safePreviews({previews:[{dataUrl:'javascript:alert(1)'},{dataUrl:'https://example.com/private'},{dataUrl:'data:image/png;base64,AQI='}]}).length,1);assert.equal(progress.safePreviews({previews:Array(20).fill({dataUrl:'data:image/png;base64,AQI='})}).length,6);});
test('completion clears notices even before any preview and ignores another operation completion',()=>{
 const nodes=new Map();const previous=global.document;
 global.document={getElementById:id=>nodes.get(id),createElement:()=>({remove(){nodes.delete(this.id);}})};
 try{const ui=progress.mount({status(){},messages:()=>({append(n){nodes.set(n.id,n);}})});
 ui.apply({requestId:'a',state:'RUNNING',progress:{stage:'RETRIEVING',notice:'图片准备失败'}});assert.ok(nodes.has('pipelineNotice'));
 ui.apply({requestId:'b',state:'COMPLETE'});assert.ok(nodes.has('pipelineNotice'));
 ui.apply({requestId:'a',state:'COMPLETE'});assert.equal(nodes.size,0);
 ui.apply({requestId:'a',state:'RUNNING',progress:{notice:'旧任务'}});ui.apply({requestId:'b',state:'RUNNING',progress:{stage:'STYLING'}});assert.equal(nodes.size,0);
 }finally{global.document=previous;}
});
