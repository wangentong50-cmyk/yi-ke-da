(function(root){
  'use strict';
  function mount(container){
    let baseline=null,depth=0,frame=null,written=null,userUntil=0;
    const children=()=>Array.from(container.children);
    const key=node=>node.chatScrollKey||node.id||'';
    const nearBottom=()=>container.scrollHeight-container.clientHeight-container.scrollTop<=48;
    function capture(){
      const top=container.getBoundingClientRect().top;
      const rows=children().filter(key).map(node=>({key:key(node),offset:node.getBoundingClientRect().top-top,bottom:node.getBoundingClientRect().bottom-top}));
      const visible=rows.findIndex(row=>row.bottom>0);
      return {follow:nearBottom(),top:container.scrollTop,anchors:visible<0?rows.slice().reverse():[...rows.slice(visible),...rows.slice(0,visible).reverse()]};
    }
    function restore(snapshot){
      if(!snapshot)return;
      let next=snapshot.top;
      if(snapshot.follow)next=container.scrollHeight-container.clientHeight;
      else {
        const current=new Map(children().filter(key).map(node=>[key(node),node]));
        for(const anchor of snapshot.anchors){const node=current.get(anchor.key);if(node){next=container.scrollTop+node.getBoundingClientRect().top-container.getBoundingClientRect().top-anchor.offset;break;}}
      }
      next=Math.max(0,Math.min(next,Math.max(0,container.scrollHeight-container.clientHeight)));
      if(Math.abs(container.scrollTop-next)>.5){written=next;container.scrollTop=next;}
      baseline=capture();
    }
    function schedule(){if(frame!==null||depth)return;frame=root.requestAnimationFrame(()=>{frame=null;restore(baseline);});}
    function intent(){userUntil=Date.now()+1200;}
    function scroll(){
      if(written!==null&&Math.abs(container.scrollTop-written)<1){written=null;return;}
      written=null;
      if(frame!==null&&Date.now()>userUntil)return;
      baseline=capture();
    }
    const resize=typeof root.ResizeObserver==='function'?new root.ResizeObserver(schedule):null;
    function observe(){resize?.disconnect();resize?.observe(container);for(const child of children())resize?.observe(child);}
    const mutation=typeof root.MutationObserver==='function'?new root.MutationObserver(()=>{observe();schedule();}):null;
    container.style.overflowAnchor='none';container.addEventListener('scroll',scroll,{passive:true});
    for(const event of ['wheel','touchstart','pointerdown','keydown'])container.addEventListener(event,intent,{passive:true});
    baseline=capture();observe();mutation?.observe(container,{childList:true,subtree:true,characterData:true});
    return {
      mutate(work,{follow=false}={}){
        if(depth)return work();
        const before=capture();if(follow)before.follow=true;
        depth++;try{return work();}finally{depth--;observe();restore(before);}
      },
      reset(){if(frame!==null)root.cancelAnimationFrame(frame);frame=null;written=null;baseline=capture();observe();},
      destroy(){resize?.disconnect();mutation?.disconnect();if(frame!==null)root.cancelAnimationFrame(frame);container.removeEventListener('scroll',scroll);for(const event of ['wheel','touchstart','pointerdown','keydown'])container.removeEventListener(event,intent);}
    };
  }
  const api={mount};if(typeof module==='object'&&module.exports)module.exports=api;else root.StorefrontScroll=api;
})(typeof globalThis!=='undefined'?globalThis:this);
