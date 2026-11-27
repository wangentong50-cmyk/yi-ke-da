(function(root){
  'use strict';
  function matchOf(item, detail) { return item?.candidateSnapshot?.colorMatch || detail?.colorMatch || {mode:'UNSPECIFIED'}; }
  function groupOf(match) { return match?.mode === 'APPROXIMATE' ? 'near' : match?.mode === 'EXACT' ? 'exact' : 'other'; }
  function operationText(state) {
    return {QUEUED:'请求已收到，正在排队',RUNNING:'正在处理，结果会自动显示',UNKNOWN:'结果尚未核实，先查询原任务，避免重复生成',FAILED:'本次操作未完成，已保留对话和选款',COMPLETE:'处理完成'}[state] || '正在提交请求';
  }
  const api={matchOf,groupOf,operationText};
  if(typeof module!=='undefined'&&module.exports)module.exports=api;else root.StorefrontFlow=api;
})(typeof globalThis!=='undefined'?globalThis:this);
