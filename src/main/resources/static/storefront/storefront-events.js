(function(root){
 'use strict';
 function create({read,readImage,show,journey,onRetry}){
  let cursor=0,epoch=0,running=false,controller=null;const warned=new Set(),delivered=new Set();
  return {reset(){cursor=0;epoch++;controller?.abort();warned.clear();delivered.clear();},cursor:()=>cursor,
   async poll(){
    if(running||!journey())return;running=true;const owner=journey(),token=epoch;
    controller=new AbortController();const signal=controller.signal;
    try{
     const batch=await read(cursor);
     const results=await Promise.all(batch.map(async event=>{
      if(owner!==journey()||token!==epoch)return;
      if(delivered.has(event.id))return true;
      let image=null;
      if(event.kind==='IMAGE'&&event.imageUrl){
       try{image=await readImage(event.imageUrl,signal);if(!image)throw new Error('Image unavailable');}
       catch(error){if(owner===journey()&&token===epoch&&!warned.has(event.id)){warned.add(event.id);onRetry?.();}return {error};}
      }
      if(owner!==journey()||token!==epoch){if(typeof image==='string'&&image.startsWith('blob:'))URL.revokeObjectURL(image);return;}
      show(event,image);delivered.add(event.id);warned.delete(event.id);return true;
     }));
     if(owner!==journey()||token!==epoch)return;
     for(let i=0;i<batch.length&&results[i]===true;i++){cursor=Math.max(cursor,batch[i].id);delivered.delete(batch[i].id);}
     const failed=results.find(value=>value?.error);if(failed)throw failed.error;
    }finally{running=false;}
   }};
 }
 // A result belongs to its initiating turn, even when it completes after newer conversation turns.
 function place(container,row,{requestId='',eventId=0}={}){
  row.chatRequestId=requestId;row.chatEventId=Number(eventId)||0;
  const rows=()=>[...container.children];
  if(row.chatEventId){
   if(rows().some(n=>n.chatEventId===row.chatEventId))return false;
   const anchors=rows().filter(n=>!n.chatEventId&&requestId&&n.chatRequestId===requestId);
   const anchor=anchors.at(-1);
   if(anchor){
    const later=rows().find(n=>n.chatEventId>row.chatEventId&&n.chatRequestId===requestId);
    const earlier=rows().filter(n=>n.chatEventId&&n.chatEventId<row.chatEventId&&n.chatRequestId===requestId).at(-1);
    container.insertBefore(row,later||(earlier||anchor).nextSibling);return true;
   }
   const later=rows().find(n=>n.chatEventId>row.chatEventId&&n.chatRequestId===requestId);
   if(later){container.insertBefore(row,later);return true;}
  }
  container.append(row);
  if(requestId&&!row.chatEventId){
   let after=row;
   for(const event of rows().filter(n=>n.chatEventId&&n.chatRequestId===requestId).sort((a,b)=>a.chatEventId-b.chatEventId)){
    container.insertBefore(event,after.nextSibling);after=event;
   }
  }
  return true;
 }
 const api={create,place};if(typeof module==='object'&&module.exports)module.exports=api;else root.StorefrontEvents=api;
})(typeof globalThis==='object'?globalThis:this);
