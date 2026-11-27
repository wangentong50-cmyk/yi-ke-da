(() => {
  const MAX=4;
  const labels={OWN_PHOTO:'我的照片',CATALOG_ITEM:'商品',RESULT_IMAGE:'穿搭图片'};
  const icon='<svg viewBox="0 0 24 24" width="17" height="17" fill="none" stroke="currentColor" stroke-width="1.7" aria-hidden="true"><path d="M5 5h14v10H9l-4 4V5Z"/><path d="M9 9h6M9 12h4"/></svg>';
  const identity=s=>JSON.stringify([s?.requestId,s?.role,Number(s?.index||0),Number(s?.eventId||0)]);
  function mount({container,read,journey,headers,prompt,available,onChoose,onPreview,toast}){
    let entries=[],selected=null,scope='',epoch=0;
    const key=id=>'storefront-image-quote:'+id;
    function save(){try{if(scope){if(selected?.length)sessionStorage.setItem(key(scope),JSON.stringify(selected));else sessionStorage.removeItem(key(scope));}}catch(_){}}
    function update(){selected=entries.length?entries.filter(e=>e.view).map(e=>e.view):null;save();render();}
    function thumbnail(view,className){
      const img=document.createElement('img');img.className=className;img.alt=view.name||labels[view.kind]||'引用图片';
      if(!view.url?.startsWith('/api/storefront/'))return img;
      fetch(view.url,{credentials:'same-origin',headers:headers(),cache:'no-store'}).then(r=>{if(!r.ok)throw new Error();return r.blob();}).then(blob=>{
        if(!img.isConnected)return;const url=URL.createObjectURL(blob);img.src=url;img.onload=img.onerror=()=>URL.revokeObjectURL(url);
      }).catch(()=>{img.alt='图片已失效，请重新引用';});return img;
    }
    function block(view,removable=false,index=0,onRemove=clear,group=null){
      const row=document.createElement('div');row.className='image-quote'+(removable?' is-draft':'');
      const preview=document.createElement('button');preview.type='button';preview.className='image-quote-preview';preview.title='点击放大';
      preview.setAttribute('aria-label','放大查看第'+index+'张引用：'+(view.name||labels[view.kind]||'图片'));
      preview.disabled=!!view.pending||!view.url?.startsWith('/api/storefront/');preview.append(thumbnail(view,'image-quote-thumb'));
      preview.onclick=()=>{const views=(typeof group==='function'?group():group)||[view];onPreview?.(views,Math.max(0,views.indexOf(view)));};row.append(preview);
      const content=document.createElement('div');content.className='image-quote-content';const label=document.createElement('span');label.className='image-quote-label';label.textContent=(index?'图 '+index+' · ':'引用 · ')+(labels[view.kind]||'图片');
      const name=document.createElement('span');name.className='image-quote-name';name.textContent=view.pending?'正在引用…':view.kind==='CATALOG_ITEM'?(view.name||'商品').replace(/[（(].*$/,''):labels[view.kind]||view.name;
      content.append(label,name);row.append(content);
      if(removable){const remove=document.createElement('button');remove.type='button';remove.className='image-quote-remove';remove.textContent='×';remove.title='取消引用';remove.setAttribute('aria-label','取消第'+index+'张图片引用');remove.onclick=onRemove;row.append(remove);}
      return row;
    }
    function render(){
      container.replaceChildren();container.hidden=!entries.length;if(!entries.length)return;
      const heading=document.createElement('div');heading.className='image-quote-heading';const count=document.createElement('span');count.textContent='已引用 '+entries.length+' / '+MAX+' 张';
      const remove=document.createElement('button');remove.type='button';remove.className='text-button';remove.textContent='全部取消';remove.onclick=clear;heading.append(count,remove);
      const list=document.createElement('div');list.className='image-quote-list';
      entries.forEach((entry,index)=>list.append(block(entry.view||{name:'正在引用',pending:true},true,index+1,()=>{entries=entries.filter(e=>e!==entry);update();prompt().focus();},()=>entries.filter(e=>e.view).map(e=>e.view))));
      container.append(heading,list);
    }
    function clear(){entries=[];selected=null;epoch++;save();render();prompt().focus();}
    async function choose(selector){
      if(!available())return;
      const currentJourney=journey();if(scope!==currentJourney)session(currentJourney);
      const id=identity(selector);if(entries.some(e=>e.id===id)){toast('这张图片已经引用了');return;}
      if(entries.length>=MAX){toast('一次最多引用4张图片，可以先移除一张');return;}
      const entry={id,view:null},revision=epoch;entries=[...entries,entry];update();
      try{const view=await read('/image-quotes/prepare',{method:'POST',headers:headers(true),body:JSON.stringify(selector)});
        if(journey()!==currentJourney||epoch!==revision||!entries.includes(entry))return;
        entry.view=view;update();onChoose?.();prompt().focus();
      }catch(error){if(epoch!==revision||journey()!==currentJourney)return;entries=entries.filter(e=>e!==entry);update();toast(error.message||'这张图片暂时无法引用');}
    }
    function button(selector){const b=document.createElement('button');b.type='button';b.className='quote-image-button';b.innerHTML=icon;b.title='引用这张图片';b.setAttribute('aria-label','引用这张图片');b.onclick=e=>{e.stopPropagation();void choose(typeof selector==='function'?selector():selector);};return b;}
    function session(id){if(scope===id)return;scope=id||'';entries=[];epoch++;try{if(scope){const stored=JSON.parse(sessionStorage.getItem(key(scope))||'null');const restored=Array.isArray(stored)?stored:stored?[stored]:[];
      for(const view of restored.slice(0,MAX))if(view?.selector&&!entries.some(e=>e.id===identity(view.selector)))entries.push({id:identity(view.selector),view});}}catch(_){}update();}
    return{button,block,choose,clear,session,current:()=>selected,selectors:()=>selected?.map(v=>v.selector)||[],count:()=>entries.length,ready:()=>entries.every(e=>e.view),selector:()=>selected?.[0]?.selector||null};
  }
  window.StorefrontQuotes={mount,MAX};
})();
