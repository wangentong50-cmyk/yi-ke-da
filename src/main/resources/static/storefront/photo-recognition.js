/* Evidence presentation never chooses a color on behalf of a customer. */
(function(root){
  'use strict';
  const isPending=v=>['NEEDS_DIRECTION','NEEDS_CONFIRMATION','NEEDS_RETAKE','REANALYZING','ANALYZING'].includes(v?.status);
  const showConversation=v=>isPending(v)||v?.status==='NO_CLOTHING';
  const decisionBody=(view,garment,mode,values,requestId)=>({id:view.id,revision:view.revision,requestId,garmentId:garment.anchorId,mode,color:values.color,category:values.category,fit:values.fit,pattern:values.pattern,polygon:values.polygon||[]});
  const labelState=s=>({READY:'已可继续',NEEDS_DIRECTION:'衣物已识别，选择搭配方向',NEEDS_CONFIRMATION:'需要你确认',NEEDS_RETAKE:'需要补拍',NO_CLOTHING:'未看到可用衣物',REANALYZING:'正在重新识别',ANALYZING:'正在识别照片',TEXT_ONLY:'本次按文字需求继续'}[s]||'等待识别');
  const technicalFailure=g=>['INVALID_RESPONSE','UNAVAILABLE'].includes(g?.evidence?.colorReview?.status);
  const inlineQuestion=(g,label=v=>({BLACK:'黑色',WHITE:'白色',GRAY:'灰色',BLUE:'蓝色'}[v]||v))=>technicalFailure(g)&&issues(g).length===1&&issues(g)[0]==='COLOR'?`视觉复核暂未完成。按已识别的${label(g.color)}继续，还是更正主色？`:issues(g).includes('CATEGORY')?'这件要保留的是哪种衣物？':`这件${({TOP:'上衣',BOTTOM:'下装',OUTERWEAR:'外套'}[g?.category]||'衣物')}主要是什么颜色？`;
  const directionChoices=()=>[{sourceCategory:'TOP',label:'保留上衣，配下装'},{sourceCategory:'BOTTOM',label:'保留下装，配上装'}];
  const relevant=g=>g?.evidence?.effectiveSource!=='NOT_REQUESTED';
  const issues=g=>g?.evidence?.pendingFields||g?.evidence?.confirmationFields||(['NEEDS_CONFIRMATION','NEEDS_RETAKE'].includes(g?.evidence?.state)?['COLOR']:[]);
  const fieldValues=(g,values,editAll=false)=>Object.fromEntries(Object.entries(values).filter(([key])=>editAll||key==='polygon'||issues(g).includes({color:'COLOR',category:'CATEGORY',fit:'FIT',pattern:'PATTERN'}[key])));
  const colorChoices=g=>[g?.evidence?.colorReview?.reviewPrimaryColor,g?.evidence?.visionPrimaryColor,g?.color,g?.evidence?.pixels?.observedNearestCode].filter((v,i,a)=>v&&v!=='UNKNOWN'&&a.indexOf(v)===i);
  const reviewed=g=>g?.evidence?.colorReview?.status?.startsWith('ACCEPTED_')&&g?.evidence?.effectiveSource!=='USER_CONFIRMED';
  const secondaryColors=g=>reviewed(g)?g.evidence.colorReview.effectiveSecondaryColors||[]:g?.evidence?.visionSecondaryColors||[];
  const reviewSummary=(g,label=v=>v)=>{const r=g?.evidence?.colorReview;if(!r)return '';if(g?.evidence?.effectiveSource==='USER_CONFIRMED')return '已按你确认的属性继续；模型和取色保留为参考。';if(r.status==='STALE_REGION')return '取色区域已更改，需要确认新区的实际主色或重新识别。';if(!r.status?.startsWith('ACCEPTED_'))return '视觉复核仍有未决项，请核对提示中的字段。';return `初识别${label(g.evidence.visionPrimaryColor||g.evidence.visionColor)} → 原图取色接近${label(g.evidence.pixels?.observedNearestCode||'UNKNOWN')} → 复核${label(r.effectivePrimaryColor)}。${r.repairCount?'已修正区域并重新取色。':''}${r.status==='ACCEPTED_FAMILY'?'细色证据不足，保留大色族。':''}`;};
  const patternSummary=g=>{const d=g?.evidence?.patternDetails;if(d?.confidence>=.7){const direction={HORIZONTAL:'横向',VERTICAL:'纵向',DIAGONAL:'斜向'}[d.direction]||'';const density={FINE:'细',BOLD:'粗'}[d.density]||'';return [g.pattern==='STRIPED'?direction+density+'条纹':({PRINTED:'印花',CHECKED:'格纹',PLAID:'格纹',SOLID:'纯色'}[g.pattern]||''),d.overlayPatterns?.length?'叠加图案：'+(d.overlayDescription||'可见印花'):''].filter(Boolean).join('，');}return {STRIPED:'条纹',PRINTED:'印花',CHECKED:'格纹',PLAID:'格纹',SOLID:'纯色'}[g?.pattern]||'';};
  function mount(bridge){
    const $=id=>document.getElementById(id);let views=[],colors={},active=null,garment=null,photo=null,polygon=[],loading=false,token=0,lastRefresh=0,editAll=false,signature='';const prompted=new Set();
    const completedContinuations=new Set(),resumeErrors=new Map();
    const continuationKey=v=>v.id+':'+v.revision;
    const visibleConversation=v=>showConversation(v)||v.status==='READY'&&!completedContinuations.has(continuationKey(v));
    function label(code){return colors[code]?.label||({UNKNOWN:'不确定',MULTICOLOR:'多色',BLACK:'黑色',WHITE:'白色',GRAY:'灰色',BLUE:'蓝色',RED:'红色',PINK:'粉色',GREEN:'绿色',CYAN:'青色',YELLOW:'黄色',PURPLE:'紫色',BROWN:'棕色',BEIGE:'米色'}[code])||code;}
    function fill(select,options,current){select.replaceChildren();for(const [value,text]of options)select.add(new Option(text,value));select.value=current||'UNKNOWN';}
    function draw(){const c=$('recognitionCanvas'),ctx=c.getContext('2d');ctx.clearRect(0,0,c.width,c.height);if(!photo)return;ctx.drawImage(photo,0,0);ctx.strokeStyle='#ff6b27';ctx.fillStyle='#ff6b27';ctx.lineWidth=3;ctx.beginPath();polygon.forEach(([x,y],i)=>i?ctx.lineTo(x*c.width,y*c.height):ctx.moveTo(x*c.width,y*c.height));if(polygon.length>2)ctx.closePath();ctx.stroke();polygon.forEach(([x,y])=>{ctx.beginPath();ctx.arc(x*c.width,y*c.height,5,0,7);ctx.fill();});$('recognitionRegionNote').textContent=`区域 ${polygon.length} 个点；可重画衣物内部区域，避开皮肤、背景和反光。`;}
    async function open(v,g){
      if(bridge.busy())return;active=v;garment=g;editAll=false;photo=null;polygon=(g.evidence?.polygon||[]).map(p=>p.slice());draw();$('recognitionOtherColor').value='';$('recognitionAdvanced').open=false;
      const fields=issues(g),choices=colorChoices(g);$('photoRecognitionTitle').textContent=fields.length?'只核对有分歧的地方':'识别结果';
      $('recognitionKnownFacts').textContent=`已保留：${label(g.color)}${categoryLabel(g.category)}，${patternSummary(g)}。${secondaryColors(g).length?'可见辅色/图案色：'+secondaryColors(g).map(label).join('、')+'。':''}${reviewSummary(g,label)}${g.visibleDescription&&g.evidence?.effectiveSource!=='USER_CONFIRMED'?' 初次描述（参考）：'+g.visibleDescription:''}`;
      const modelColor=g.evidence?.visionPrimaryColor&&g.evidence.visionPrimaryColor!=='UNKNOWN'?g.evidence.visionPrimaryColor:g.evidence?.visionColor||g.color;
      $('recognitionKnownFacts').textContent+=(g.evidence?.reason?' '+g.evidence.reason:'');
      $('recognitionEvidence').textContent=fields.includes('COLOR')?`这件${categoryLabel(g.category)}主要是什么颜色？模型判断${label(modelColor)}，局部取色接近${label(g.evidence?.pixels?.observedNearestCode||'UNKNOWN')}。`:fields.includes('CATEGORY')?'这是什么衣物？颜色会保留。':'选择要更正的属性。';
      $('recognitionQuickColors').replaceChildren();if(fields.includes('COLOR'))for(const c of colorChoices(g)){const b=button(label(c),()=>{$('recognitionColor').value=c;$('recognitionOtherColor').value='';if(fields.length===1)void decide('CONFIRM_FIELDS',true);});$('recognitionQuickColors').append(b);}
      fill($('recognitionColor'),[['UNKNOWN','请选择颜色'],['MULTICOLOR','多色'],...Object.entries(colors).map(([c,s])=>[c,s.label])],g.color);
      fill($('recognitionCategory'),[['UNKNOWN','请选择品类'],['TOP','上衣'],['BOTTOM','下装'],['OUTERWEAR','外套'],['ONE_PIECE','连衣裙/连体衣'],['SHOES','鞋'],['BAG','包'],['ACCESSORY','配饰']],g.category);
      fill($('recognitionFit'),[['UNKNOWN','版型不确定'],['REGULAR','常规'],['SLIM','修身'],['LOOSE','宽松'],['RELAXED','宽松休闲'],['OVERSIZED','宽大']],g.fit);
      fill($('recognitionPattern'),[['UNKNOWN','图案不确定'],['SOLID','纯色'],['STRIPED','条纹'],['CHECKED','格纹'],['PLAID','格纹'],['PRINTED','印花']],g.pattern);
      showFields(choices.length?fields.filter(f=>f!=='COLOR'):fields);$('recognitionConfirm').hidden=!fields.length||fields.length===1&&fields[0]==='COLOR'&&choices.length>0;
      if(fields.includes('COLOR')&&choices.length)$('recognitionQuickColors').append(button('其他颜色',()=>{showFields(fields);$('recognitionConfirm').hidden=false;}));prompted.add(v.id+':'+v.revision+':'+g.anchorId);
      if(!$('photoRecognitionDialog').open)$('photoRecognitionDialog').showModal();
      const journey=bridge.session()?.journeyId;const img=new Image();img.onload=()=>{if(journey!==bridge.session()?.journeyId||active?.id!==v.id||garment?.anchorId!==g.anchorId)return;photo=img;$('recognitionCanvas').width=img.naturalWidth;$('recognitionCanvas').height=img.naturalHeight;draw();};img.onerror=()=>bridge.notice('原照片无法读取，请补拍或重新上传');img.src=v.imageUrl+'?revision='+v.revision;
    }
    async function refresh(force=false){
      if(!force&&Date.now()-lastRefresh<4000)return;lastRefresh=Date.now();
      const journey=bridge.session()?.journeyId;const epoch=++token;if(!journey){views=[];$('photoRecognitionCard').hidden=true;return;}
      try{const [next,palette]=await Promise.all([bridge.api('/photo-recognition/current',{headers:bridge.headers()}),Object.keys(colors).length?Promise.resolve(colors):bridge.api('/photo-recognition/colors',{headers:bridge.headers()}).catch(()=>({}))]);if(epoch!==token||journey!==bridge.session()?.journeyId)return;views=next;colors=palette;const nextSignature=JSON.stringify(views.map(v=>[v.id,v.revision,v.status]));if(force||signature!==nextSignature||!document.getElementById('recognitionConversation')&&views.some(visibleConversation)){signature=nextSignature;render();}}
      catch(e){if(epoch===token&&journey===bridge.session()?.journeyId){if(!views.length)$('photoRecognitionCard').hidden=true;}}
    }
    function categoryLabel(c){return {TOP:'上衣',BOTTOM:'下装',OUTERWEAR:'外套',ONE_PIECE:'连衣裙/连体衣',SHOES:'鞋',BAG:'包',ACCESSORY:'配饰'}[c]||'衣物';}
    function button(text,action){const b=document.createElement('button');b.type='button';b.className='secondary';b.textContent=text;b.onclick=action;return b;}
    function showFields(fields){for(const el of document.querySelectorAll('[data-recognition-field]'))el.hidden=!fields.includes(el.dataset.recognitionField);}
    function alreadyAsked(text){const replies=Array.from($('messages').querySelectorAll('.message.assistant:not(#recognitionConversation) .bubble'));return replies.at(-1)?.textContent?.includes(text)||false;}
    function render(){const box=$('photoRecognitionList');box.replaceChildren();$('photoRecognitionCard').hidden=!views.length;
      const directionBatches=new Set();
      let conversation=$('recognitionConversation');if(!views.some(visibleConversation)){conversation?.remove();conversation=null;}else if(!conversation){conversation=document.createElement('article');conversation.id='recognitionConversation';conversation.className='message assistant recognition-conversation';}if(conversation){conversation.replaceChildren();$('messages').append(conversation);}
      for(const v of views){const row=document.createElement('div');row.className='recognition-photo';const title=document.createElement('strong');title.textContent=labelState(v.status);row.append(title);
        const inline=document.createElement('div');inline.className='bubble recognition-inline';
        if(v.status==='READY'&&visibleConversation(v)){
          inline.append(Object.assign(document.createElement('p'),{textContent:resumeErrors.get(continuationKey(v))||'照片里的衣服已确认，搭配条件已保留。'}));
          const retry=button(resumeErrors.has(continuationKey(v))?'按已确认衣服重试':'继续找搭配',()=>void resume(v));retry.disabled=views.some(isPending);inline.append(retry);conversation?.append(inline);
        }
        if(v.status==='NEEDS_DIRECTION'){const batch=v.result.turnBinding||v.id;if(!directionBatches.has(batch)){directionBatches.add(batch);inline.replaceChildren();if(!alreadyAsked('你想保留照片中的上衣找下装，还是保留下装找上衣？'))inline.append(Object.assign(document.createElement('p'),{textContent:'你想保留照片中的上衣找下装，还是保留下装找上衣？'}));for(const c of directionChoices())inline.append(button(c.label,()=>void resume(v,true,c.sourceCategory)));conversation?.append(inline);}row.append(Object.assign(document.createElement('p'),{textContent:'确定方向后只检查相关衣物，鞋、包等不会要求逐项确认。'}));row.append(button('本次不使用照片',()=>void textOnly(v)));box.append(row);continue;}
        for(const g of (v.result.garments||[]).filter(relevant)){const b=button(`${g.evidence?.state==='IGNORED'?'已忽略 · ':''}${label(g.color)} · ${categoryLabel(g.category)} · ${issues(g).length?'核对这一处':'查看'}`,()=>void open(v,g));row.append(b);const p=document.createElement('p');p.textContent=`${label(g.color)}${categoryLabel(g.category)}，${patternSummary(g)}${secondaryColors(g).length?'，辅色/图案色：'+secondaryColors(g).map(label).join('、'):''}。${reviewSummary(g,label)}`;if(!['NEEDS_CONFIRMATION','READY'].includes(v.status))inline.append(p);if(v.status==='NEEDS_CONFIRMATION'&&issues(g).length){
          const question=document.createElement('p');question.className='recognition-question';question.textContent=inlineQuestion(g,label);if(!alreadyAsked(question.textContent))inline.append(question);
          if(issues(g).includes('CATEGORY')){
            for(const [code,text]of [['TOP','上衣'],['BOTTOM','下装'],['OUTERWEAR','外套']])inline.append(button(text,()=>void inlineDecide(v,g,{category:code})));
            const more=document.createElement('details'),summary=document.createElement('summary');summary.textContent='更多品类';more.append(summary,button('连衣裙/连体衣',()=>void inlineDecide(v,g,{category:'ONE_PIECE'})));inline.append(more);
          }
          else {
            const choices=[...colorChoices(g),'BLACK','WHITE','GRAY','BLUE','RED','PINK','GREEN'].filter((c,i,a)=>a.indexOf(c)===i).slice(0,9);
            for(const c of choices.slice(0,3))inline.append(button(technicalFailure(g)&&c===g.color?'按'+label(c)+'继续':label(c),()=>void inlineDecide(v,g,{color:c})));
            const other=document.createElement('details'),summary=document.createElement('summary');summary.textContent='其他颜色';other.append(summary);
            for(const c of choices.slice(3))other.append(button(label(c),()=>void inlineDecide(v,g,{color:c})));
            const input=document.createElement('input');input.type='text';input.placeholder='例如：酒红色、樱花粉';input.setAttribute('aria-label','衣物实际主色');other.append(input,button('确认颜色',()=>{if(input.value.trim())void inlineDecide(v,g,{color:input.value.trim()});}));inline.append(other);
          }
        }}
        if(v.status==='NO_CLOTHING'){inline.replaceChildren(Object.assign(document.createElement('p'),{textContent:'暂未识别到可用衣物。补拍一张，或按文字需求继续？'}));inline.append(button('补拍/上传',()=>bridge.retake()),button('按文字需求继续',()=>void textOnly(v)));}if(v.status==='NEEDS_RETAKE'){inline.replaceChildren(Object.assign(document.createElement('p'),{textContent:'这次没有识别到可用衣物。可以重新识别，或补拍要保留的衣服；搭配需求已保留。'}));inline.append(button('重新识别',()=>void resume(v,true)),button('补拍/上传',()=>bridge.retake()));}if(['ANALYZING','REANALYZING'].includes(v.status))inline.replaceChildren(Object.assign(document.createElement('p'),{textContent:'正在识别照片中的衣物…'}));if(showConversation(v))conversation?.append(inline);
        if(isPending(v)){const hint=document.createElement('p');hint.textContent=v.status==='NEEDS_RETAKE'?'请补拍清晰照片；原检索目标会保留。':'确认这张照片的关键属性后继续，目标条件不会自动改变。';row.append(hint);}
        if(['REANALYZING','ANALYZING'].includes(v.status)){const cancel=document.createElement('button');cancel.type='button';cancel.className='secondary';cancel.textContent='本次不使用照片';cancel.onclick=()=>void textOnly(v);row.append(cancel);}
        if(!['REANALYZING','ANALYZING'].includes(v.status)){const extras=document.createElement('details');extras.className='recognition-extras';const summary=document.createElement('summary');summary.textContent='其他照片操作';extras.append(summary);const retry=document.createElement('button');retry.type='button';retry.className='secondary';retry.textContent='重新识别这张照片';retry.onclick=()=>void resume(v,true);extras.append(retry);const skip=document.createElement('button');skip.type='button';skip.className='secondary';skip.textContent='本次不使用照片';skip.onclick=()=>void textOnly(v);extras.append(skip);const manual=document.createElement('button');manual.type='button';manual.className='secondary';manual.textContent='我来指定衣物';manual.onclick=()=>void textOnly(v,'MANUAL_GARMENT');if(!(v.result.garments||[]).length)row.append(manual);else extras.append(manual);row.append(extras);}
        if(isPending(v)||v.status==='NO_CLOTHING'){const retake=document.createElement('button');retake.type='button';retake.className='secondary';retake.textContent='补拍/重新上传';retake.onclick=()=>bridge.retake();row.append(retake);}
        if(['READY','TEXT_ONLY'].includes(v.status)){const b=document.createElement('button');b.type='button';b.className='secondary';b.textContent='按确认结果继续';b.disabled=views.some(isPending);b.onclick=()=>void resume(v);row.append(b);}box.append(row);
      }
    }
    async function inlineDecide(v,g,values){
      if(loading||bridge.busy())return;loading=true;const journey=bridge.session()?.journeyId;let ready=null;
      try{
        const next=await bridge.api('/photo-recognition/confirm',{method:'POST',headers:bridge.headers(true),body:JSON.stringify(decisionBody(v,g,'CONFIRM_ONE_FIELD',values,crypto.randomUUID()))});
        if(journey!==bridge.session()?.journeyId)return;
        await refresh(true);if(next.status==='READY'&&!views.some(isPending))ready=next;
      }catch(e){if(journey===bridge.session()?.journeyId){bridge.notice(e.message);await refresh(true);}}
      finally{loading=false;}
      if(ready)await resume(ready);
    }
    async function textOnly(v,mode='TEXT_ONLY'){if(loading||bridge.busy())return;const journey=bridge.session()?.journeyId;loading=true;let ready=null;try{const next=await bridge.api('/photo-recognition/confirm',{method:'POST',headers:bridge.headers(true),body:JSON.stringify({id:v.id,revision:v.revision,requestId:crypto.randomUUID(),mode})});if(journey===bridge.session()?.journeyId){await refresh(true);if(next.status==='TEXT_ONLY'&&!views.some(isPending))ready=next;}}catch(e){bridge.notice(e.message);}finally{loading=false;}if(ready)await resume(ready);}
    async function decide(mode,continueAfter=false){if(loading||bridge.busy()||!active||!garment)return;loading=true;const journey=bridge.session()?.journeyId;let ready=null;
      $('recognitionActionStatus').textContent='正在保存本次选择…';
      try{let values={color:$('recognitionOtherColor').value.trim()||$('recognitionColor').value,category:$('recognitionCategory').value,fit:$('recognitionFit').value,pattern:$('recognitionPattern').value,polygon};if(mode==='CONFIRM_FIELDS')values=fieldValues(garment,values,editAll);const d=decisionBody(active,garment,mode,values,crypto.randomUUID());const next=await bridge.api('/photo-recognition/'+(mode==='REGION'?'region':'confirm'),{method:'POST',headers:bridge.headers(true),body:JSON.stringify(d)});
        if(journey!==bridge.session()?.journeyId)return;active=next;garment=next.result.garments.find(x=>x.anchorId===garment.anchorId);prompted.add(next.id+':'+next.revision+':'+garment.anchorId);await refresh(true);$('recognitionActionStatus').textContent=mode==='REGION'?'已重算区域，请核对结果':mode==='RESET'?'已撤回选择，请重新确认':mode==='IGNORE_GARMENT'?'本次已忽略这件衣物；其余衣物继续保留':'已保存本次决定；原目标和长期偏好没有更改';
        if(continueAfter&&['READY','TEXT_ONLY'].includes(next.status)&&!views.some(isPending)){ready=next;$('photoRecognitionDialog').close();}else {const pending=(next.result.garments||[]).find(g=>relevant(g)&&issues(g).length);await open(next,pending||garment);}
      }catch(e){if(journey===bridge.session()?.journeyId){$('recognitionActionStatus').textContent=e.message;await refresh(true);const latest=views.find(v=>v.id===active?.id);const current=latest?.result?.garments?.find(g=>g.anchorId===garment?.anchorId);if(current)await open(latest,current);}}
      finally{loading=false;}if(ready)await resume(ready);
    }
    async function resume(v,retry=false,sourceCategory=null){if(bridge.busy()||loading)return;bridge.setBusy(true);const journey=bridge.session()?.journeyId;
      try{const body={id:v.id,revision:String(v.revision)};if(sourceCategory)body.sourceCategory=sourceCategory;const queued=await bridge.postOnce('/photo-recognition/'+(retry?'retry':'continue'),{method:'POST',headers:bridge.headers(true),body:JSON.stringify(body)});const result=await bridge.awaitOperation(queued,journey);if(journey===bridge.session()?.journeyId){bridge.showReply(result);if((result.attachments||result.reply?.attachments||[]).some(a=>a.selectionRank>0)){completedContinuations.add(continuationKey(v));resumeErrors.delete(continuationKey(v));}else if(!retry)resumeErrors.set(continuationKey(v),'衣服已确认，这次尚未拿到可展示的搭配，可以按原条件重试。');await refresh(true);}}
      catch(e){if(journey===bridge.session()?.journeyId){resumeErrors.set(continuationKey(v),'这次没有完成，已确认的衣服和搭配条件都在，可以直接重试。');bridge.notice(e.message);await refresh(true);}}finally{if(journey===bridge.session()?.journeyId)bridge.setBusy(false);}
    }
    $('recognitionCanvas').onclick=e=>{if(loading||!photo)return;const r=e.target.getBoundingClientRect();if(polygon.length>=40){bridge.notice('区域最多40个点');return;}polygon.push([(e.clientX-r.left)/r.width,(e.clientY-r.top)/r.height]);draw();};
    $('recognitionClearRegion').onclick=()=>{polygon=[];draw();};$('recognitionSampleRegion').onclick=()=>void decide('REGION');$('recognitionConfirm').onclick=()=>void decide('CONFIRM_FIELDS',true);$('recognitionBroad').onclick=()=>void decide('BROAD',true);$('recognitionUnspecified').onclick=()=>void decide('UNSPECIFIED',true);$('recognitionReset').onclick=()=>void decide('RESET');$('recognitionIgnore').onclick=()=>void decide('IGNORE_GARMENT',true);$('recognitionEditAll').onclick=()=>{editAll=true;showFields(['COLOR','CATEGORY','FIT','PATTERN']);$('recognitionConfirm').hidden=false;};
    $('recognitionRetake').onclick=()=>{$('photoRecognitionDialog').close();bridge.retake();};$('closePhotoRecognition').onclick=()=>$('photoRecognitionDialog').close();
    function reset(){++token;lastRefresh=0;signature='';prompted.clear();completedContinuations.clear();resumeErrors.clear();views=[];active=null;garment=null;photo=null;polygon=[];$('photoRecognitionCard').hidden=true;$('recognitionConversation')?.remove();if($('photoRecognitionDialog').open)$('photoRecognitionDialog').close();}
    return {refresh,reset};
  }
  const api={mount,isPending,showConversation,decisionBody,labelState,issues,fieldValues,colorChoices,relevant,secondaryColors,reviewSummary,directionChoices,inlineQuestion,technicalFailure,patternSummary};if(typeof module==='object'&&module.exports)module.exports=api;root.StorefrontPhotoRecognition=api;
})(typeof window==='undefined'?globalThis:window);
