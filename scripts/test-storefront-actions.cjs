const { test } = require('node:test');
const assert = require('node:assert/strict');
const { present } = require('../src/main/resources/static/storefront/storefront-actions.js');
const board = ['TRY_ON', 'TRY_ON_PHOTO', 'CANCEL_TRY_ON', 'BACK_TO_CANDIDATES', 'PREVIOUS_BATCH', 'MORE_OPTIONS', 'DISLIKE', 'TRY_ON_SINGLE']
  .map(id => ({ id, label: id === 'TRY_ON_SINGLE' ? '只试穿刚选的下装' : id === 'TRY_ON' ? '试穿这套' : id }));
test('old history shows only three distinct main actions with contextual labels', () => {
  const p = present(board);
  assert.deepEqual(p.visible.map(a=>a.id), ['TRY_ON','BACK_TO_CANDIDATES','DISLIKE']);
  assert.deepEqual(p.visible.map(a=>a.label), ['试穿这套','换件下装','搭配不合适']);
  assert.equal(p.more.find(a=>a.id==='TRY_ON_PHOTO').label,'换张照片');
  assert.equal(p.more.find(a=>a.id==='TRY_ON_SINGLE').label,'只试这件下装');
  assert.equal(p.more.find(a=>a.id==='MORE_OPTIONS').label,'再推荐一批下装');
});
test('missing person photograph keeps photo trial as the primary action', () => {
  const p = present(board.filter(a=>a.id!=='TRY_ON'));
  assert.equal(p.visible[0].id,'TRY_ON_PHOTO');assert.equal(p.visible[0].label,'拍照试穿这套');
});
test('gallery navigation has one control per action, never duplicates workflow footer', () => {
  const p=present([{id:'MORE_OPTIONS',label:'换一批'}, {id:'PREVIOUS_BATCH',label:'上一批'}, {id:'NEXT_BATCH',label:'下一批'}, {id:'CANCEL_TRY_ON',label:'先不试穿'}],true);
  assert.deepEqual(p.visible.map(a=>a.id),['CANCEL_TRY_ON']);assert.equal(p.more.length,0);
});
test('gallery leaves room for one next-batch button while preserving every other action under more',()=>{
 const input=['MAKE_BOARD','TRY_ON_SINGLE','FIND_COMPANION','BACK_TO_CANDIDATES','MORE_OPTIONS','PREVIOUS_BATCH','NEXT_BATCH'].map(id=>({id,label:id}));
 const p=present(input,true);assert.equal(p.visible.length,2);
 assert.deepEqual(new Set([...p.visible,...p.more].map(a=>a.id)),new Set(['MAKE_BOARD','TRY_ON_SINGLE','FIND_COMPANION','BACK_TO_CANDIDATES']));
});
test('duplicate action ids are collapsed and every stage has at most three expanded choices',()=>{
  const p=present([...board,...board]);assert.equal(p.visible.length,3);assert.equal(p.more.length,5);
});
test('owned photo direction ids and recovery instructions are preserved',()=>{
  const a=[{id:'OWN_MATCH|session|TOP',label:'推荐下装（保留上装）'},{id:'OWN_MATCH|session|BOTTOM',label:'推荐上装（保留下装）'}];
  assert.deepEqual(present(a).visible.map(x=>x.label),a.map(x=>x.label));
  assert.equal(present([{id:'TRY_ON',label:'重试刚才这套'},{id:'REPLACE_TRY_ON_PHOTO',label:'换张照片再试'}]).visible[0].label,'重试刚才这套');
});

test('anchor clarification shows the three exact owned choices without rewriting their labels',()=>{
 const labels=['搭刚选的牛仔夹克','搭照片里的上衣','单独挑条裤子'];
 const actions=labels.map((label,index)=>({id:`VISUAL_APPROVE|request-v2|${index}`,label}));
 const rendered=present(actions);
 assert.deepEqual(rendered.visible.map(a=>a.label),labels);
 assert.deepEqual(rendered.visible.map(a=>a.id),actions.map(a=>a.id));
 assert.equal(rendered.more.length,0);
});

test('anchor history expands latest three garments and keeps independent action under more',()=>{
 const labels=['搭棕色衬衫','搭藏蓝色长袖上衣','搭白色条纹上衣','搭照片里的上衣','单独挑条裤子'];
 const actions=labels.map((label,index)=>({id:`VISUAL_APPROVE|history-v1|${index}`,label}));
 const rendered=present(actions);
 assert.deepEqual(rendered.visible.map(a=>a.label),labels.slice(0,3));
 assert.deepEqual(rendered.more.map(a=>a.label),labels.slice(3));
 assert.equal(new Set([...rendered.visible,...rendered.more].map(a=>a.id)).size,5);
});
