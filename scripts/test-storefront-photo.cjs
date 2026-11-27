const {test} = require('node:test');
const assert = require('node:assert/strict');
const photo = require('../src/main/resources/static/storefront/storefront-photo.js');
test('old upload-to-fit button uses the now ready model without asking for another photo',()=>{
  const old=[{id:'TRY_ON_PHOTO',label:'拍照试穿这套'},{id:'BACK_TO_CANDIDATES',label:'换件上衣'}];
  assert.deepEqual(photo.actions(old,{readyForTryOn:true}),[{id:'TRY_ON',label:'试穿这套'},old[1]]);
  assert.equal(photo.resolveAction('TRY_ON_PHOTO',{readyForTryOn:true}),'TRY_ON');
  assert.equal(old[0].id,'TRY_ON_PHOTO');
});
test('unverified or missing photos never gain a trial action',()=>{
  const a=[{id:'TRY_ON_PHOTO',label:'拍照试穿'}];
  for(const p of [null,{}, {available:true,readyForTryOn:false}]){
    assert.deepEqual(photo.actions(a,p),a);assert.equal(photo.resolveAction('TRY_ON_PHOTO',p),'TRY_ON_PHOTO');
  }
});
test('ready state removes redundant photo action without duplicating the trial button',()=>{
  const a=[{id:'TRY_ON',label:'试穿这套'},{id:'TRY_ON_PHOTO',label:'换张照片'},{id:'RETAKE_PERSON_PHOTO',label:'重新拍照'}];
  assert.deepEqual(photo.actions(a,{readyForTryOn:true}).map(a=>a.id),['TRY_ON','RETAKE_PERSON_PHOTO']);
  assert.equal(photo.resolveAction('RETAKE_PERSON_PHOTO',{readyForTryOn:true}),'RETAKE_PERSON_PHOTO');
});
