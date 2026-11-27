(function(root){'use strict';
 const valid=s=>s&&typeof s.label==='string'&&typeof s.hex==='string'&&/^#[0-9a-f]{6}$/i.test(s.hex)&&['PRIMARY','SECONDARY','TARGET'].includes(s.role);
 function view(info,match){const swatches=(info?.colorSwatches||[]).filter(valid).slice(0,4),target=valid(info?.targetSwatch)&&['EXACT','INTERPRETED','APPROXIMATE','SAME_FAMILY','SECONDARY'].includes(match?.mode)?info.targetSwatch:null;return {swatches,target,mode:match?.mode||'UNSPECIFIED',difference:typeof match?.difference==='string'?match.difference.slice(0,180):''};}
 function productName(name){return (typeof name==='string'?name:'候选衣服').replace(/\s*[（(](?:颜色标签匹配|按颜色解释匹配|按颜色候选解释匹配|近似色|同色系补充|含目标辅色|辅色[／/]).*$/s,'').trim();}
 function reason(info,match){
  const label={EXACT:'颜色符合要求',INTERPRETED:'按你的颜色描述挑选',APPROXIMATE:'与目标颜色接近',SAME_FAMILY:'同色系替代',SECONDARY:'含目标色点缀，主色不同'}[match?.mode];
  if(label)return label;
  const text=typeof info?.explanation==='string'?info.explanation:'';
  if(text.startsWith('这件的')&&text.length<=45)return text.replace('已明确的','').replace(/。$/,'');
  return text.includes('互补单品')?'搭配你保留的衣服':'符合你挑选的品类';
 }
 function render(panel,info,match){panel.replaceChildren();const value=view(info,match);panel.hidden=!value.swatches.length;if(panel.hidden)return;panel.title='颜色条按颜色名称显示参考色；照片、光线和屏幕可能影响实际观感。';
  const rows=document.createElement('div');rows.className='candidate-color-rows';
  function group(title,colors){
   const box=document.createElement('div');box.className='candidate-color-group';
   const heading=document.createElement('span');heading.className='candidate-color-title';heading.textContent=title;box.append(heading);
   const strip=document.createElement('div');strip.className='candidate-color-strip';strip.setAttribute('role','img');strip.setAttribute('aria-label',title+'：'+colors.map(c=>c.label).join('、'));
   for(const c of colors){const block=document.createElement('span');block.style.backgroundColor=c.hex;block.style.flexGrow=c.role==='PRIMARY'?'3':'1';block.title=(c.role==='SECONDARY'?'辅色：':'')+c.label;strip.append(block);}
   box.append(strip);const names=document.createElement('span');names.className='candidate-color-names';
   names.textContent=colors.map(c=>c.label+(c.role==='SECONDARY'?'（辅色）':'')).join(' · ');box.append(names);rows.append(box);
  }
  if(value.target)group('目标色',[value.target]);group('商品色',value.swatches);panel.append(rows);
 }
 const api={view,render,productName,reason};if(typeof module==='object'&&module.exports)module.exports=api;root.StorefrontColors=api;
})(typeof window==='undefined'?globalThis:window);
