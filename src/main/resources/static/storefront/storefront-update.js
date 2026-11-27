(function(root){
  'use strict';
  const key='storefront-pending-update-draft';
  function create({version,notice,snapshot,reload,storage,now=()=>Date.now()}) {
    let shown=false;
    return {
      observe(serverVersion){if(serverVersion&&version&&serverVersion!==version)this.require();},
      require(){if(!shown){shown=true;notice();}},
      refresh(){
        const draft=snapshot();
        if(draft.blocked)return '请等当前步骤结束，再更新页面。照片或录音仍在处理中。';
        if(draft.files)return '请先发送或移除待上传照片，再更新页面。';
        try {
          storage.removeItem(key);
          if(draft.text&&draft.journey)storage.setItem(key,JSON.stringify({journey:draft.journey,text:draft.text,at:now()}));
        }catch(unavailable){if(draft.text)return '暂时无法保留输入，请先发送这段文字，再更新页面。';}
        reload();return '';
      },
      restore(journey){
        try {
          const raw=storage.getItem(key);storage.removeItem(key);if(!raw)return '';
          const saved=JSON.parse(raw);
          return saved.journey===journey&&typeof saved.text==='string'&&saved.text.length<=20000
            &&now()-saved.at>=0&&now()-saved.at<300000?saved.text:'';
        }catch(invalid){return '';}
      }
    };
  }
  const api={create};if(typeof module==='object'&&module.exports)module.exports=api;else root.StorefrontUpdate=api;
})(typeof globalThis==='object'?globalThis:this);
