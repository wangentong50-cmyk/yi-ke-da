const {test}=require('node:test');
const assert=require('node:assert/strict');
const {groupOf,matchOf,operationText}=require('../src/main/resources/static/storefront/storefront-flow.js');
test('a saved match wins over subsequently loaded generic catalog details',()=>{
 const item={candidateSnapshot:{colorMatch:{mode:'APPROXIMATE',targetColor:'BLUE',actualColor:'CYAN'}}};
 assert.equal(groupOf(matchOf(item,{colorMatch:{mode:'UNSPECIFIED'}})),'near');
 assert.equal(matchOf(item).actualColor,'CYAN');
});
test('legacy items are never claimed to be exact color matches',()=>{
 assert.equal(groupOf(matchOf({name:'蓝色'})),'other');
 assert.equal(groupOf({mode:'EXACT'}),'exact');
});
test('unknown operation offers reconciliation, not a claim of failure or success',()=>{
 assert.match(operationText('UNKNOWN'),/尚未核实/);assert.match(operationText('QUEUED'),/排队/);
 assert.match(operationText('RUNNING'),/处理/);assert.match(operationText('COMPLETE'),/完成/);
});
