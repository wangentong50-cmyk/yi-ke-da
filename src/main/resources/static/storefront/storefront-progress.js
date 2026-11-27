(function(root){'use strict';
 const labels={PHOTO_IDENTIFY:'正在识别衣服…',PHOTO_PIXELS:'正在核对颜色…',PHOTO_REVIEW:'正在复核颜色…',RETRIEVING:'正在找搭配…',CHECKING_IMAGES:'正在检查图片…',CANDIDATES_READY:'正在整理候选…',STYLING:'正在比较配色…',PACKAGING:'正在整理结果…'};
 const label=stage=>labels[stage]||'正在处理本次需求…';
 const safePreviews=p=>(p?.previews||[]).filter(x=>x&&typeof x.dataUrl==='string'&&/^data:image\/(png|jpeg|webp);base64,[A-Za-z0-9+/=]+$/.test(x.dataUrl)).slice(0,6);
 function mount(bridge){let signature='',request='';
  function reset(){signature='';request='';document.getElementById('pipelinePreview')?.remove();document.getElementById('pipelineNotice')?.remove();}
  function apply(op){if(!op)return;if(['COMPLETE','FAILED','UNKNOWN'].includes(op.state)){if(request===op.requestId)reset();return;}if(!op.progress)return;if(request&&request!==op.requestId)reset();request=op.requestId;
   bridge.status(label(op.progress.stage));if(op.progress.notice){let note=document.getElementById('pipelineNotice');if(!note){note=document.createElement('p');note.id='pipelineNotice';note.className='hint';bridge.messages().append(note);}note.textContent=op.progress.notice;}const images=safePreviews(op.progress),key=JSON.stringify([op.requestId,images.map(x=>[x.name,x.dataUrl])]);if(!images.length||key===signature)return;signature=key;request=op.requestId;
   let article=document.getElementById('pipelinePreview');if(!article){article=document.createElement('article');article.id='pipelinePreview';article.className='message assistant';bridge.messages().append(article);}article.replaceChildren();const box=document.createElement('div');box.className='bubble';const title=document.createElement('p');title.textContent='候选预览 · 整理中';box.append(title);const gallery=document.createElement('div');gallery.className='pipeline-preview-gallery';
   for(const value of images){const figure=document.createElement('figure'),img=document.createElement('img'),caption=document.createElement('figcaption');img.src=value.dataUrl;img.alt=value.name||'候选衣物';caption.textContent=value.name||'候选衣物';figure.append(img,caption);gallery.append(figure);}box.append(gallery);article.append(box);
  }
  return {apply,reset};
 }
 const api={label,safePreviews,mount};if(typeof module==='object'&&module.exports)module.exports=api;root.StorefrontProgress=api;
})(typeof window==='undefined'?globalThis:window);
