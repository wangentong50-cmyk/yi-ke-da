const {test}=require('node:test');
const assert=require('node:assert/strict');
const chat=require('../src/main/resources/static/storefront/storefront-chat.js');
test('long recommendation descriptions remain losslessly available without hiding the next question',()=>{
 const full='已为你挑好几件。\n'+Array.from({length:20},(_,n)=>`候选${n+1}：款式说明和穿搭建议。`).join('\n')+'\n想先试哪件？';
 const view=chat.textView(full);
 assert.equal(view.details,full);assert.match(view.preview,/想先试哪件？/);assert.ok(view.preview.length<full.length/2);
});
test('approximate color, missing evidence and actual failure remain visible in long replies',()=>{
 const full='推荐如下。\n'+('这里有一些穿搭说明。\n'.repeat(30))+'近似色，与目标蓝色有差别。\n试穿失败，原照片已保留。\n证据不足，需要确认颜色。';
 const v=chat.textView(full);assert.equal(v.details,full);
 for(const text of ['近似色','与目标蓝色有差别','试穿失败','证据不足'])assert.ok(v.preview.includes(text));
});
test('short clarification and the full customer transcript are never folded',()=>{
 assert.deepEqual(chat.textView('上衣主要是什么颜色？'),{preview:'上衣主要是什么颜色？',details:''});
 const user='用户的完整语音转写。'.repeat(100);assert.deepEqual(chat.textView(user,'user'),{preview:user,details:''});
});
test('unknown category is shown as pending while a fine color keeps the server label',()=>{
 assert.equal(chat.fieldLabel({dimension:'CATEGORY',value:'',options:[{value:'TOP',label:'上衣'}]}),'待确定');
 assert.equal(chat.fieldLabel({dimension:'COLOR',value:'BURGUNDY',valueLabel:'酒红色',options:[]}),'酒红色');
 assert.equal(chat.conditionLabel({fields:[{dimension:'CATEGORY',value:'BOTTOM',valueLabel:'下装'}]}),'找下装 · 调整');
});
test('photo edits automatically continue only after accepted server action and never submit fitting',()=>{
 assert.equal(chat.followUp('VISUAL_EDIT|v|COLOR:GRAY',{accepted:true,actions:[{id:'MORE_OPTIONS'}]}),'MORE_OPTIONS');
 assert.equal(chat.followUp('VISUAL_EDIT|v|COLOR:GRAY',{accepted:true,actions:[],reply:{actions:[{id:'MORE_OPTIONS'}]}}),'MORE_OPTIONS');
 for(const result of [{accepted:false,actions:[{id:'MORE_OPTIONS'}]},{accepted:true,actions:[{id:'TRY_ON'}]},{message:'offline'}])assert.equal(chat.followUp('VISUAL_EDIT|v|COLOR:GRAY',result),'');
 assert.equal(chat.followUp('TRY_ON',{accepted:true,actions:[{id:'MORE_OPTIONS'}]}),'');
});
