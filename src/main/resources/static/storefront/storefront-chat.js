(function(root){
  'use strict';
  // Presentation only: preserve the full reply and never collapse a required decision or error.
  function textView(text, role = 'assistant', context = {}) {
    const full = typeof text === 'string' ? text : '';
    if(role==='assistant'&&context.candidateCount>0&&full.length>100&&!/[？?]|失败|无法|超时|尚未核实|证据不足|授权|请确认|是否同意/.test(full)){
      const lead=context.outfitCount===context.candidateCount?`找到 ${context.outfitCount} 套搭配，点击“选这套”继续。`:`找到 ${context.candidateCount} 件${context.hasAlternatives?'，替代色和点缀款已标注':'可选款式'}。`;
      return {preview:lead,details:full};
    }
    if (role !== 'assistant' || full.length <= 240) return {preview:full,details:''};
    const lines = full.split(/\n+/).map(s=>s.trim()).filter(Boolean);
    const important = line => /[？?]|近似|色差|与目标.*差|未完成|失败|无法|超时|尚未核实|证据不足|不确定|授权|同意/.test(line);
    let lead=lines[0]||'';
    if (!important(lead) && lead.length>160) {
      const boundary=lead.lastIndexOf('。',160);
      lead=boundary>10?lead.slice(0,boundary+1):lead.slice(0,160)+'…';
    }
    const visible=[lead,...lines.filter(important)].filter((line,i,a)=>line&&a.indexOf(line)===i);
    const preview=visible.join('\n');
    return preview===full?{preview:full,details:''}:{preview,details:full};
  }
  function fieldLabel(field) {
    return field.valueLabel || field.options?.find(o=>o.value===field.value)?.label
      || (field.value ? field.value : field.dimension==='CATEGORY'?'待确定':'不限');
  }
  function conditionLabel(view) {
    const category=view?.fields?.find(f=>f.dimension==='CATEGORY');
    return category?.value ? `找${fieldLabel(category)} · 调整` : '调整找款条件';
  }
  function followUp(action, result) {
    if (!action?.startsWith('VISUAL_EDIT|') || result?.accepted !== true) return '';
    const actions=[...(result.actions||[]),...(result.reply?.actions||[])];
    return actions.some(a=>a.id==='MORE_OPTIONS')?'MORE_OPTIONS':'';
  }
  const api={textView,fieldLabel,conditionLabel,followUp};
  if(typeof module==='object'&&module.exports)module.exports=api;else root.StorefrontChat=api;
})(typeof globalThis==='undefined'?this:globalThis);
