(function(root) {
  'use strict';
  function create({read, show, journey, busy}) {
    let epoch=0, inFlight=false, expected='', enabled=false;
    const seen=new Set();
    return {
      reset() { epoch++; expected=''; enabled=false; seen.clear(); },
      selecting() { epoch++; expected=''; enabled=false; },
      resume() { epoch++; expected=''; enabled=true; },
      selected(requestId) { epoch++; expected=requestId || ''; enabled=!!expected; },
      async restore() {
        const token=++epoch, owner=journey();
        const value=await read();
        if(token!==epoch||owner!==journey())return;
        expected=value?.requestId||''; enabled=!!expected;
        if(['COMPLETE','FAILED'].includes(value?.state))seen.add(expected);
      },
      async poll() {
        if(!enabled||inFlight||busy()||!journey())return;
        inFlight=true;
        const token=epoch, owner=journey();
        try {
          const value=await read();
          if(token!==epoch||owner!==journey()||busy()||!value?.requestId||
              (expected&&value.requestId!==expected)||seen.has(value.requestId))return;
          if(!['COMPLETE','FAILED'].includes(value.state))return;
          seen.add(value.requestId);
          if(value.response&&!value.response.superseded)show(value.response,value.requestId);
        } finally { inFlight=false; }
      }
    };
  }
  const api={create};
  if(typeof module==='object'&&module.exports)module.exports=api;
  else root.StorefrontBoard=api;
})(typeof globalThis==='object'?globalThis:this);
