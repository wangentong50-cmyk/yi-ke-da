(function(root) {
  'use strict';
  const guarded=new Set(['TRY_ON','TRY_ON_PHOTO','TRY_ON_SINGLE','MAKE_BOARD','DISLIKE','LIKE','FIND_COMPANION',
    'BACK_TO_CANDIDATES','MORE_OPTIONS','PREVIOUS_BATCH','NEXT_BATCH','CANCEL_TRY_ON','REPLACE_TRY_ON_PHOTO']);
  function create({read,confirm,journey}) {
    let pending=false,epoch=0;
    return {
      reset(){epoch++;pending=false;},
      async prepare(actionId,sourceRequestId) {
        if(actionId.startsWith('GARMENT_MORE|')||actionId.startsWith('GARMENT_REVIEW|')||actionId.startsWith('GARMENT_RETRY|')||actionId.startsWith('MESSAGE_RETRY|')||actionId.startsWith('QUOTE_CHOOSE|'))return {actionId,sourceRequestId};
        if(!guarded.has(actionId))return {actionId};
        if(pending)return null;
        if(!sourceRequestId)throw new Error('这个旧按钮缺少搭配信息，请刷新后重新点选');
        pending=true;
        const token=epoch,owner=journey();
        try {
          const preview=await read({actionId,sourceRequestId});
          if(token!==epoch||owner!==journey())return null;
          if(preview.confirmationRequired&&!await confirm(preview))return null;
          if(token!==epoch||owner!==journey())return null;
          return {actionId,sourceRequestId,contextToken:preview.contextToken,confirmHistorical:!!preview.confirmationRequired};
        } finally {if(token===epoch)pending=false;}
      }
    };
  }
  function mount(dialog) {
    let settle=null;
    function finish(value){if(!settle)return;const done=settle;settle=null;dialog.close();done(value);}
    dialog.querySelector('[data-confirm]').onclick=()=>finish(true);
    dialog.querySelector('[data-cancel]').onclick=()=>finish(false);
    dialog.addEventListener('cancel',event=>{event.preventDefault();finish(false);});
    return {
      reset(){finish(false);},
      show(preview){
        finish(false);
        dialog.querySelector('[data-summary]').textContent=preview.summary||'之前选中的搭配';
        const image=dialog.querySelector('img');
        const safe=typeof preview.imageUrl==='string'&&preview.imageUrl.startsWith('/api/storefront/timeline-assets/');
        image.hidden=!safe;if(safe)image.src=preview.imageUrl;else image.removeAttribute('src');
        return new Promise(resolve=>{settle=resolve;dialog.showModal();});
      }
    };
  }
  const api={create,mount,guarded:id=>guarded.has(id)};
  if(typeof module==='object'&&module.exports)module.exports=api;else root.StorefrontActionGuard=api;
})(typeof globalThis==='object'?globalThis:this);
