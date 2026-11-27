(() => {
  const $ = (selector) => document.querySelector(selector);
  function resizeComposer(){
    const input=$('#prompt');if(!input)return;
    const lineHeight=parseFloat(getComputedStyle(input).lineHeight)||24;
    const max=Math.max(64,Math.min(180,Math.ceil(lineHeight*6+20),Math.floor(window.innerHeight*.3)));
    input.style.height='auto';
    const height=Math.max(42,input.scrollHeight);
    input.style.height=Math.min(height,max)+'px';
    input.style.overflowY=height>max?'auto':'hidden';
  }
  const panels = ['activation', 'entry', 'account', 'guide'];
  let session = null;
  let mode = 'login';
  let selected = [];
  const imageQuotes=StorefrontQuotes.mount({container:$('#imageQuoteDraft'),read:api,journey:()=>session?.journeyId,headers,prompt:()=>$('#prompt'),toast,
    available:()=>{if(!session){toast('请先开始本次体验');return false;}if(busy||activeDraft){toast('当前步骤仍在处理，请稍候再引用');return false;}if(selected.length){toast('请先发送或移除待上传照片');return false;}return true;},
    onChoose:()=>{pendingScenario='';$('#prompt').placeholder='想怎么改，或想找什么？';resizeComposer();},
    onPreview:(views,index)=>{previewItems=views.map(view=>({url:view.url,name:view.name||'引用图片'}));void showPreview(index);}
  });
  const chatScroll=StorefrontScroll.mount($('#messages'));
  const messageOccurrences=new Map();
  const uiScript=[...document.scripts].find(s=>new URL(s.src||location.href).pathname==='/storefront/storefront.js');
  const pageUpdate=StorefrontUpdate.create({
    version:uiScript?new URL(uiScript.src).searchParams.get('v'):'',notice:()=>{$('#pageUpdate').hidden=false;},
    snapshot:()=>({journey:session?.journeyId,text:$('#prompt').value,files:selected.length+pendingPhotoFiles.length+imageQuotes.count(),
      blocked:busy||!!activeDraft||!!voiceInput?.active()||$('#cameraDialog')?.open||$('#historicalActionDialog').open}),
    reload:()=>location.reload(),storage:sessionStorage
  });
  $('#updatePageButton').onclick=()=>{const reason=pageUpdate.refresh();if(reason)toast(reason);};
  const actionConfirmation=StorefrontActionGuard.mount($('#historicalActionDialog'));
  const actionGuard=StorefrontActionGuard.create({
    read:body=>api('/actions/prepare',{method:'POST',headers:headers(true),body:JSON.stringify(body)}),
    confirm:preview=>actionConfirmation.show(preview),journey:()=>session?.journeyId
  });
  const backgroundBoard=StorefrontBoard.create({
    read:()=>api('/actions/board-state',{headers:headers()}),
    show:(value,requestId)=>{const result=bindReply(value,requestId);result.reply?showReply(result.reply,result.nextActions||[]):message('assistant',result.message||'搭配图暂未完成',[],result.nextActions||[],'',result);},
    journey:()=>session?.journeyId,busy:()=>busy
  });
  const imageEvents=StorefrontEvents.create({
    read:after=>api('/events?after='+after,{headers:headers()}),
    readImage:async (url,signal)=>{const response=await fetch(url,{credentials:'same-origin',headers:headers(),cache:'no-store',signal:AbortSignal.any([signal,AbortSignal.timeout(20000)])});if(!response.ok)throw new Error('图片读取暂未完成');return URL.createObjectURL(await response.blob());},
    show:(event,url)=>message('assistant',event.text,url?[{url,previewUrl:event.imageUrl,alt:event.text}]:[],url?[]:event.actions||[],'图片任务',{requestId:event.sourceRequestId,eventId:event.id}),
    journey:()=>session?.journeyId,
    onRetry:()=>toast('图片已完成，暂时读取失败，正在自动重试…')
  });
  let pendingScenario = '';
  let busy = false;
  let voiceInput = null;
  let cursor = 0;
  let dragDepth = 0;
  let pollTimer = null;
  let polling = false;
  let activeDraft = null;
  let draftPollTimer = null;
  let photoConsentGranted = false;
  let photoConsentVersion = '';
  let pendingPhotoFiles = [];
  let previewItems = [];
  let previewIndex = 0;
  let previewObjectUrl = '';
  let previewEpoch = 0;
  let sourcePhoto = null;
  let pendingPhotoPurpose = 'AUTO';
  let pendingPhotoIntent = null;
  let photoThumbnailUrl = '';
  let photoThumbnailId = '';
  let feedbackCandidate = null;
  const candidateDetails = new Map();
  let candidateDetailsLoading = null;
  const viewedCandidates = new Set();
  const pipelineProgress=window.StorefrontProgress?.mount({messages:()=>$('#messages'),status:text=>{$('#taskStatus').hidden=false;$('#taskStatusText').textContent=text;}});
  const photoRecognition=window.StorefrontPhotoRecognition?.mount({api,headers,postOnce,awaitOperation,session:()=>session,busy:()=>busy,setBusy,notice:toast,showReply,retake:()=>void choosePhotoSource(false)});
  const sessionActivity = window.StorefrontSessionActivity.create({
    read: () => api('/session'),
    renew: (journeyId, processing) => api('/sessions/activity', {
      method: 'POST', headers: headers(true), body: JSON.stringify({ journeyId, processing })
    }),
    processing: () => busy || !!voiceInput?.active() || ['WAITING', 'RUNNING'].includes(activeDraft?.state),
    onUpdate: value => { if (session?.journeyId === value.journeyId) session.journeyExpiresAt = value.journeyExpiresAt; },
    onWarning: seconds => {
      $('#idleNotice').hidden = !seconds;
      if (seconds) $('#idleNoticeText').textContent = `长时间没有操作，本次体验将在 ${seconds} 秒后结束。`;
    },
    onExpire: reason => {
      // Clear shared-screen content immediately; never show it to the next visitor.
      const csrf = session?.csrfToken;
      const journeyId = session?.journeyId;
      $('#prompt').value = ''; resizeComposer(); $('#imageInput').value = '';
      selected = []; renderPreviews(); resetMessages(); setSession(null);
      if (csrf && reason === 'IDLE') void api('/sessions/idle-expire', {
        method: 'POST', headers: { 'X-Storefront-CSRF': csrf, 'Content-Type': 'application/json' },
        body: JSON.stringify({ journeyId })
      }).catch(() => {});
      toast(reason === 'REPLACED' ? '本次体验已在其他窗口切换，请刷新确认。' : '长时间没有操作或本次体验已结束，请重新开始；会员偏好仍保留。');
    }
  });
  for (const name of ['pointerdown', 'keydown', 'input', 'change', 'wheel', 'touchstart'])
    document.addEventListener(name, event => { if (event.isTrusted) sessionActivity.presence(); }, { passive: true, capture: true });
  setInterval(() => { if (session) void sessionActivity.tick(); }, 5000);
  $('#continueExperience').onclick = () => { void sessionActivity.touch().then(() => sessionActivity.tick()).catch(error => toast(error.message)); };
  async function recordLearning(kind, action, quiet = false) {
    if (!session || !action || !['CATALOG_CANDIDATE','EXTERNAL_COMPANION','TEMPORARY_EXTERNAL_CANDIDATE'].includes(action.type)) return;
    const journey = session.journeyId;
    const key = journey + '|' + candidateKey(action);
    if (kind === 'VIEW' && viewedCandidates.has(key)) return;
    try {
      const result = await postOnce('/learning-events', { method:'POST', headers:headers(true), body:JSON.stringify({kind,action}) });
      if (session?.journeyId !== journey) return;
      if (kind === 'VIEW') viewedCandidates.add(key);
      if (!quiet) { toast(result.message); void refreshPreferenceSummary(); }
    } catch (error) { if (!quiet) toast(error.message || '记录未保存，请重试'); }
  }
  async function openInsights(execution = false) {
    if (!session) return;
    const journey = session.journeyId;
    $('#learningTitle').textContent = execution ? '本次处理记录' : '本次学到了什么';
    $('#learningList').replaceChildren();
    $('#learningNotice').textContent = '正在读取本次记录…';
    if (!$('#learningDialog').open) $('#learningDialog').showModal();
    try {
      const data = await api('/journey-insights', {headers:headers()});
      if (session?.journeyId !== journey) { $('#learningDialog').close(); return; }
      $('#learningNotice').textContent = execution ? data.state.nextStep : '看图和选款只影响这次推荐，试穿不等于喜欢。会员明确反馈会记入账号；可以随时撤回。';
      const list = $('#learningList');
      function heading(text) { const h=document.createElement('h3'); h.textContent=text; list.append(h); }
      function row(title, note, retract) {
        const item=document.createElement('div'); item.className='insight-item';
        const content=document.createElement('div'); const strong=document.createElement('strong'); strong.textContent=title;
        const p=document.createElement('p'); p.textContent=note; content.append(strong,p); item.append(content);
        if(retract) { const b=document.createElement('button');b.type='button';b.className='secondary';b.textContent='撤回';
          b.onclick=async()=>{if(busy){toast('当前步骤仍在处理，请稍后撤回');return;} b.disabled=true;
            try{await api(retract,{method:'DELETE',headers:headers()});await refreshPreferenceSummary();await openInsights(false);}
            catch(error){toast(error.message||'撤回失败');b.disabled=false;}};item.append(b); }
        list.append(item);
      }
      if(execution) {
        heading('当前状态'); row(`已展示 ${data.state.shownCount} 件 · 当前候选 ${data.state.currentCandidateCount} 件`,data.state.nextStep);
        for(const g of data.state.selectedItems)row(g.role==='BOTTOM'?'已选下装':'已选上衣',g.name);
        const plan=data.state.taskPlan;
        if(plan?.planId){
          heading('本次任务进度');
          const planStates={VALIDATED:'计划已核验',RUNNING:'执行中',WAITING_USER:'等待你的选择',WAITING_TASK:'等待图片结果',RECOVERING:'正在核实结果',COMPLETED:'已完成',CANCELLED:'旧目标已停止',EXPIRED:'本次任务已过期'};
          row(`第 ${plan.revision} 版 · ${planStates[plan.status]||plan.status}`,`规划与对话 ${plan.modelRequestsUsed} 次 · 工具 ${plan.toolRoundsUsed} 轮`);
          const stepLabels={PREPARE_ANCHOR:'准备保留的衣服',RETRIEVE:'找互补衣服',SELECT:'选款',COMPOSE:'生成搭配图',CONFIRM:'确认试穿',SUBMIT:'提交图片任务',RECEIPT:'核实结果',PUBLISH:'返回图片'};
          const stepOrder=Object.keys(stepLabels);
          const orderedSteps=[...(plan.steps||[])].sort((a,b)=>stepOrder.indexOf(a.action)-stepOrder.indexOf(b.action));
          for(const step of orderedSteps)row(stepLabels[step.action]||'当前步骤',step.status==='SUCCEEDED'?'已完成':'等待本步条件');
          if(plan.recoveryHint?.message)row('接下来怎么处理',plan.recoveryHint.message);
          const links=document.createElement('div');
          for(const name of ['PLAN.md','TODO.md']){const a=document.createElement('a');a.href=`/api/storefront/task-plan/${name}`;a.target='_blank';a.rel='noopener';a.textContent=`查看 ${name}`;links.append(a,document.createTextNode('  '));}
          list.append(links);
        }
        heading('请求与异步任务');
        const kinds={MESSAGE:'对话 / 照片',SELECT:'选款',WORKFLOW:'下一步操作',FEEDBACK:'反馈'};
        const states={QUEUED:'排队中',RUNNING:'处理中',COMPLETE:'已处理',COMPLETED:'已完成',SUCCEEDED:'已完成',FAILED:'未完成'};
        for(const op of data.operations)row(`${kinds[op.kind]||'请求'} · ${states[op.state]||op.state}`,`${new Date(op.createdAt).toLocaleTimeString()} · 请求 ${op.requestId.slice(0,8)}`);
        heading('执行依据');
        const labels={RECOMMENDATION_CONTEXT:'本轮推荐条件',PHOTO_REQUIREMENTS:'照片场景更新',KNOWLEDGE_RETRIEVAL:'穿搭经验依据',GUIDE_SEMANTICS:'理解需求',GUIDE_CONSTRAINTS:'核验筛选条件',RANKING_POLICY:'合格候选排序',RETRIEVAL:'目录检索',COMPANION_RANK:'互补搭配',CANDIDATE_FUNNEL:'分阶段筛选',ORCHESTRATION:'选择编排模式',EXPERT_RUN:'专家执行记录',EXPERT_STEP:'专家分析 / 评审',EXPERT_COLLABORATION:'专家协作结果',EXECUTION_BUDGET:'执行预算',TASK_START:'启动图片任务',TASK_END:'图片任务结果',OPERATION_START:'开始处理',OPERATION_END:'完成处理',WEATHER_CONTEXT:'天气依据'};
        for(const d of data.decisions){const f=d.facts||{};let note=`${d.elapsedMs} 毫秒 · ${d.resultCount} 个结果`;
          if(d.kind==='KNOWLEDGE_RETRIEVAL'){const states={RETRIEVED:'已检索',CACHE_HIT:'复用同条件知识',DISABLED:'未启用',UNAVAILABLE:'暂不可用，保留原推荐',NO_APPLICABLE_EVIDENCE:'没有适用证据',NOT_APPLICABLE:'场景不适用'};note+=` · ${states[f.status]||f.status} · ${(f.evidence||[]).map(e=>e.ruleId+' '+e.title).join('；')}`;if(f.rejected?.length)note+=` · 排除 ${f.rejected.length} 条不适用规则`;}
          if(d.kind==='RECOMMENDATION_CONTEXT'){const scene={DAILY:'日常',COMMUTE:'通勤',EVENT:'活动',TRAVEL:'旅行',SPORT:'运动'};note=`${f.anchorPresent?'保留已选衣服':'独立找款'} · ${scene[f.occasion]||'未限定场景'} · ${f.weather?.city?f.weather.city+' '+f.weather.temperature+'℃':f.withoutWeather?'按确认条件继续，不使用天气':'没有天气快照'} · 已加载 ${f.preferenceCount??0} 条适用偏好`;}
          if(d.kind==='VECTOR_RETRIEVAL'){const v=f.diagnostics||{};note=`原始召回 ${v.returnedDocuments??'—'} 件 · 版本有效 ${v.versionAccepted??'—'} 件 · 来源/版本拒绝 ${v.provenanceRejected??'—'} 件 · 条件拒绝 ${v.hardCriteriaRejected??'—'} 件 · 有效候选 ${f.effectiveHits??0} 件`;if(v.execution==='UNAVAILABLE')note+=' · 向量服务暂不可用';if(v.execution==='QUERY_CACHE')note+=' · 复用查询缓存';}
          if(d.kind==='ORCHESTRATION')note+=f.prepare?' · 受控子任务':' · 主执行路径';
          if(d.kind==='EXPERT_COLLABORATION'){const r=f.result||{};const modes={DIRECT:'直接推荐',DETERMINISTIC_CHILDREN:'证据诊断',SINGLE_LLM:'单专家分析',LLM_CHILDREN:'搭配专家 + 独立评审'};const status={DIRECT:'无需专家',EVIDENCE_ONLY:'完成证据诊断',CANARY_DISABLED:'模型试点未启用',PASS:'评审通过',ABSTAIN:'证据不足，保留原候选',NEED_INFO:'需要补充条件',NO_PROGRESS:'无新进展，保留原候选',RESULT_UNKNOWN:'结果待核实，未重复执行',BUDGET_EXHAUSTED:'预算已到，保留原候选',STALE:'已忽略旧版本',INVALID_OUTPUT:'输出未通过校验',REVISION_LIMIT:'已达修订上限',MODEL_UNAVAILABLE:'专家暂不可用'};note+=` · ${modes[r.mode]||'受控协作'} · ${status[r.status]||r.status||'待核实'} · ${r.modelCalls||0} 次专家请求`;
            if(f.revision)note+=` · 计划版本 ${f.revision}`;}
          if(d.kind==='EXPERT_STEP'){const roles={STYLIST:'搭配分析',CRITIC:'证据评审',RETRIEVAL_DIAGNOSTIC:'召回诊断'};note+=` · ${roles[f.role]||f.role} · 第 ${f.round} 轮 · ${f.decision}`;if(f.usage?.reported)note+=` · ${f.usage.totalTokens} Token`;}
          if(f.poolCount!=null)note+=` · 合格池 ${f.poolCount} 件`;
          if(f.selected?.length)note+=` · 展示 ${f.selected.length} 件`;
          if(f.state)note+=` · ${f.state}`;
          if(f.modelBudget)note+=` · 规划与对话：${f.modelRequests??'—'}/${f.modelBudget} 次模型请求、${f.toolRounds??'—'}/${f.toolBudget} 轮工具`;
          row(d.kind==='VECTOR_RETRIEVAL'?'商品向量召回':labels[d.kind]||d.kind,note);}
      } else {
        heading('你明确告诉我的');
        const strong=data.explicitFeedback.filter(e=>e.active);
        const likes=data.events.filter(e=>e.active&&e.strength==='EXPLICIT');
        if(!strong.length&&!likes.length)row('还没有明确的喜好反馈','在衣服下方点击“喜欢”或“不喜欢”，我会按真实反馈调整。');
        for(const e of strong){const scope=e.savedLongTerm?'账号长期':'仅本次';
          const text=e.preferenceLabels.join('、');
          row(`不喜欢这件 · ${scope}`,text||'仅排除这件，没有猜测其他属性。',`/feedback-evidence/${encodeURIComponent(e.feedbackId)}`);}
        for(const e of likes)row(`喜欢 ${e.facts.name} · ${e.savedLongTerm?'账号长期':'仅本次'}`,'只记住喜欢这件，不推断整类颜色或版型。',`/learning-events/${encodeURIComponent(e.eventId)}`);
        heading('本次选择过程');
        const weak=data.events.filter(e=>e.active&&e.strength==='WEAK');
        if(!weak.length)row('还没有看图或选款记录','这些记录不会进入账号长期偏好。');
        for(const e of weak.slice(0,30))row(`${({VIEW:'看过大图',SELECT:'选中过',TRY_ON:'试穿过'})[e.kind]||'操作'} · ${e.facts.name}`,'仅本次生效，可撤回。',`/learning-events/${encodeURIComponent(e.eventId)}`);
        if(session.principalType==='MEMBER'){const button=document.createElement('button');button.className='secondary';button.type='button';button.textContent='查看或纠正账号全部偏好';button.onclick=()=>{$('#learningDialog').close();void openPreferences();};list.append(button);}
      }
    } catch(error) { $('#learningNotice').textContent=error.message||'记录暂时无法加载，请重试'; }
  }

  function isOutfitAction(action) { return ['PERSONAL_OUTFIT','EXTERNAL_OUTFIT'].includes(action?.type); }
  function candidateKey(action) { return [action?.type, action?.recommendationId, action?.selectionSessionId, action?.candidateId, action?.optionId].join('|'); }
  function clearPhotoThumbnail() {
    if (photoThumbnailUrl) URL.revokeObjectURL(photoThumbnailUrl);
    photoThumbnailUrl = ''; photoThumbnailId = '';
    $('#currentPhotoThumbnail').removeAttribute('src'); $('#currentPhotoPreviewButton').hidden = true;
  }
  async function loadCandidateDetails() {
    if (candidateDetailsLoading) return candidateDetailsLoading;
    const journey = session?.journeyId;
    candidateDetailsLoading = api('/candidate-details', { headers: headers() }).then(values => {
      if (session?.journeyId !== journey) return;
      candidateDetails.clear();
      for (const value of values) candidateDetails.set(candidateKey(value.action), value);
    }).catch(() => {}).finally(() => { candidateDetailsLoading = null; });
    return candidateDetailsLoading;
  }
  async function refreshConditions() {
    const journey=session?.journeyId;if(!journey){$('#conditionCard').hidden=true;return;}
    try {
      const view=await api('/current-conditions',{headers:headers()});if(session?.journeyId!==journey)return;
      $('#conditionCard').hidden=!view.active;if(!view.active){if($('#conditionDialog').open)$('#conditionDialog').close();return;}
      $('#conditionToggle').textContent=StorefrontChat.conditionLabel(view);
      const box=$('#conditionFields');box.replaceChildren();
      for(const field of view.fields||[]) {
        const label=document.createElement('label');label.textContent=field.label;
        const select=document.createElement('select');select.setAttribute('aria-label',`修改${field.label}`);
        for(const option of field.options||[]){const el=document.createElement('option');el.value=option.value;el.textContent=option.label;select.append(el);}
        if(![...select.options].some(o=>o.value===field.value)){const el=document.createElement('option');el.value=field.value;el.textContent=StorefrontChat.fieldLabel(field);el.disabled=!field.value;select.append(el);}
        select.value=field.value;select.onchange=()=>{if(busy){select.value=field.value;toast('当前步骤仍在处理');return;}
          $('#conditionDialog').close();
          void runAction(`VISUAL_EDIT|${view.version}|${field.dimension}:${select.value}`,`修改${field.label}为${select.selectedOptions[0].textContent}`);};
        label.append(select);box.append(label);
      }
      $('#conditionExclusions').textContent=(view.excluded||[]).join('、');
      $('#conditionExclusions').hidden=!(view.excluded||[]).length;
      $('#conditionAnchor').textContent=view.anchor?'保留的衣服不变':'';
      $('#conditionAnchor').hidden=!view.anchor;
    } catch(_) { $('#conditionCard').hidden=true; }
  }
  $('#conditionToggle').onclick=()=>{if(!busy&&!$('#conditionCard').hidden)$('#conditionDialog').showModal();};
  $('#closeConditions').onclick=()=>$('#conditionDialog').close();
  async function refreshPreferenceSummary() {
    void refreshConditions();
    void photoRecognition?.refresh();
    const journey = session?.journeyId;
    if (!journey) return;
    try {
      const view = await api('/recommendation-context', { headers: headers() });
      if (session?.journeyId !== journey) return;
      $('#preferenceSummaryText').textContent = view.summary;
    } catch (_) { /* Do not claim preferences loaded when the request fails. */ }
  }
  function openCandidateFeedback(item) {
    if (busy || !session) { toast('当前步骤仍在处理'); return; }
    feedbackCandidate = item;
    $('#feedbackCandidateName').textContent = item.name || '当前候选';
    const info = candidateDetails.get(candidateKey(item.selectionAction));
    const styleChoices = (info?.attributes || []).filter(attr => attr.dimension === 'STYLE')
      .map(attr => ['STYLE:' + attr.value, '不想要' + attr.label]);
    const fabricChoices = (info?.attributes || []).filter(attr => attr.dimension === 'FABRIC_APPEARANCE')
      .map(attr => ['FABRIC_APPEARANCE:' + attr.value, '不想要' + attr.label]);
    const shapeChoices = (info?.attributes || []).filter(attr => ['LENGTH','SLEEVE','LEG_SHAPE','SILHOUETTE'].includes(attr.dimension))
      .map(attr => [attr.dimension + ':' + attr.value, '不想要' + attr.label]);
    const toneChoices = (info?.attributes || []).filter(attr => attr.dimension === 'COLOR_TONE')
      .map(attr => ['COLOR_TONE:' + attr.value, attr.value === 'DARK' ? '颜色太暗，想明亮些' : '不想要这类浅色']);
    const hasColor = (info?.attributes || []).some(attr => attr.dimension === 'COLOR');
    const hasPattern = (info?.attributes || []).some(attr => attr.dimension === 'PATTERN');
    const hasFit = (info?.attributes || []).some(attr => attr.dimension === 'FIT');
    const near=StorefrontFlow.matchOf(item,info).mode==='APPROXIMATE';
    const groups = [
      ['颜色不合适', [...(near ? [['TARGET_COLOR','这次不选这种近似色（仅本次）']] : []), ...(hasColor ? [['COLOR', near?'我不喜欢这种颜色（会员会记住）':'不想要这件的颜色']] : []), ...toneChoices]],
      ['版型不喜欢', [...(hasFit ? [['FIT_CLOSER', '太宽松，想合身些'], ['FIT_LOOSER', '太紧，想宽松些']] : []), ...shapeChoices]],
      ['面料观感不喜欢', fabricChoices],
      ['风格不喜欢', [...(hasPattern ? [['PATTERN', '不想要这种图案']] : []), ...styleChoices]]
    ];
    const box = $('#feedbackReasons'); box.replaceChildren();
    for (const [heading, choices] of groups) {
      const group = document.createElement('details'); group.className = 'feedback-group';
      const summary = document.createElement('summary');
      const title = document.createElement('span'); title.textContent = heading;
      const count = document.createElement('span'); count.className = 'feedback-group-count'; count.textContent = '展开选择';
      summary.append(title, count); group.append(summary);
      const panel = document.createElement('div'); panel.className = 'feedback-group-options';
      if (!choices.length) { const note = document.createElement('p'); note.textContent = '这项属性尚未核实，可在对话里说说想换成什么样。'; panel.append(note); }
      for (const [code, text] of choices) {
        const label = document.createElement('label'); label.className = 'feedback-reason';
        const input = document.createElement('input'); input.type = 'checkbox'; input.name = 'reason'; input.value = code;
        input.onchange = () => {
          if(input.checked&&code==='TARGET_COLOR')for(const other of box.querySelectorAll('input'))if(other!==input)other.checked=false;
          if(input.checked&&code!=='TARGET_COLOR')for(const other of box.querySelectorAll('input[value=TARGET_COLOR]'))other.checked=false;
          if (input.checked && ['FIT_CLOSER', 'FIT_LOOSER'].includes(code))
            for (const other of panel.querySelectorAll('input')) if (other !== input) other.checked = false;
          const selectedCount = panel.querySelectorAll('input:checked').length;
          count.textContent = selectedCount ? `已选 ${selectedCount} 项` : '展开选择';
          group.classList.toggle('has-selection', selectedCount > 0);
        };
        const caption = document.createElement('span'); caption.textContent = text; label.append(input, caption); panel.append(label);
      }
      group.append(panel); box.append(group);
    }
    $('#candidateFeedbackDialog').showModal();
  }
  async function submitFeedback(request, label) {
    if (busy || !session) return;
    const journey = session.journeyId; setBusy(true); message('user', label);
    try {
      const queued = await postOnce('/candidate-feedback', { method: 'POST', headers: headers(true), body: JSON.stringify(request) });
      const result = await awaitOperation(queued, journey);
      if (session?.journeyId !== journey) return;
      candidateDetails.clear();
      result.reply ? showReply(result.reply, result.actions || []) : message('assistant', result.message, [], result.actions || []);
      await refreshPreferenceSummary();
    } catch (error) { if (session?.journeyId === journey) message('assistant', error.message); }
    finally { if (session?.journeyId === journey) setBusy(false); }
  }
  $('#candidateFeedbackForm').onsubmit = event => {
    event.preventDefault(); const item = feedbackCandidate; if (!item) return;
    const reasons = [...$('#feedbackReasons').querySelectorAll('input:checked')].map(input => input.value);
    if (reasons.length > 6) { toast('最多选六个原因，也可以只选最在意的一项'); return; }
    if (reasons.includes('FIT_CLOSER') && reasons.includes('FIT_LOOSER')) { toast('请选太宽松或太修身中的一个'); return; }
    const reasonLabels = [...$('#feedbackReasons').querySelectorAll('input:checked')].map(input => input.nextElementSibling.textContent);
    $('#candidateFeedbackDialog').close(); feedbackCandidate = null;
    void submitFeedback({ mode: 'DISLIKE', action: item.selectionAction, reasons }, `第 ${item.selectionRank} 件不合适${reasonLabels.length ? '：' + reasonLabels.join('、') : ''}，换掉这一件`);
  };
  $('#closeCandidateFeedback').onclick = $('#cancelCandidateFeedback').onclick = () => { $('#candidateFeedbackDialog').close(); feedbackCandidate = null; };
  $('#closeOutfitHistory').onclick = () => $('#outfitHistoryDialog').close();
  $('#outfitHistoryButton').onclick = async () => {
    if (busy || !session) { toast('当前步骤仍在处理'); return; }
    const journey = session.journeyId;
    try {
      const versions = await api('/outfit-history', { headers: headers() });
      if (session?.journeyId !== journey) return;
      const box = $('#outfitHistoryList'); box.replaceChildren();
      if (!versions.length) { const empty = document.createElement('p'); empty.textContent = '生成搭配图后，会保存在这里。'; box.append(empty); }
      for (const [index, version] of versions.entries()) {
        const card = document.createElement('article'); card.className = 'outfit-history-card';
        const img = document.createElement('img'); img.alt = version.summary || '历史搭配图';
        const response = await fetch(version.imageUrl, { credentials: 'same-origin', cache: 'no-store', headers: headers() });
        if (session?.journeyId !== journey) return;
        if (response.ok) { img.src = URL.createObjectURL(await response.blob()); img.onload = () => URL.revokeObjectURL(img.src); }
        const label = document.createElement('p'); label.textContent = `第 ${versions.length - index} 套 · ${version.summary || '上下装搭配'}`;
        const restore = document.createElement('button'); restore.className = 'secondary'; restore.type = 'button'; restore.textContent = '恢复这套';
        restore.onclick = () => { $('#outfitHistoryDialog').close(); void runAction('RESTORE_OUTFIT|' + version.sourceRequestId, '恢复这套搭配'); };
        card.append(img, label, restore); box.append(card);
      }
      $('#outfitHistoryDialog').showModal();
    } catch (error) { toast(error.message); }
  };

  function show(name) { panels.forEach(id => { $('#' + id).hidden = id !== name; }); document.body.classList.toggle('guide-active', name === 'guide'); if(name==='guide')requestAnimationFrame(resizeComposer); }
  let toastTimer=null;
  function toast(message) { const node = $('#toast'); clearTimeout(toastTimer);node.textContent = message; node.classList.add('show'); toastTimer=setTimeout(() => {node.classList.remove('show');node.textContent='';toastTimer=null;}, 3200); }
  function headers(json = false) { return { 'X-Storefront-CSRF': session?.csrfToken || '', ...(json ? { 'Content-Type': 'application/json' } : {}) }; }
  async function api(path, options = {}) {
    // User mutations renew before submission, including a click at the idle boundary.
    // Read-only event/status polling and the renewal endpoint itself cannot renew.
    if (session && ['POST','PUT','PATCH','DELETE'].includes((options.method || 'GET').toUpperCase()) && !['/sessions/activity','/sessions/logout'].includes(path)
        && !path.startsWith('/members/') && !path.startsWith('/sessions/') && !path.startsWith('/device/'))
      await sessionActivity.touch();
    const controller=new AbortController();const timer=setTimeout(()=>controller.abort(),20000);
    let response;try { response = await fetch('/api/storefront' + path, { credentials: 'same-origin', cache: 'no-store', ...options, signal:controller.signal }); } finally {clearTimeout(timer);}
    const body = await response.json().catch(() => ({}));
    pageUpdate.observe(response.headers.get('X-Storefront-UI-Version'));
    if(body.code==='CLIENT_REFRESH_REQUIRED')pageUpdate.require();
    if (!response.ok) throw Object.assign(new Error(body.message || '服务暂时不可用，请稍后重试'),
      { code: body.code || '', status: response.status });
    return body;
  }
  async function postOnce(path, options) {
    const requestId = crypto.randomUUID();
    const journey = session?.journeyId;
    const requestOptions = { ...options, headers: { ...options.headers, 'X-Storefront-Request-ID': requestId } };
    for (let attempt = 0; attempt < 60; attempt++) {
      if (session?.journeyId !== journey) throw Object.assign(new Error('会话已结束'), { status: 410 });
      try { return bindReply(await api(path, requestOptions),requestId); }
      catch (error) {
        if (error.code !== 'REQUEST_RUNNING' && error.status) throw error;
        await new Promise(resolve => setTimeout(resolve, 1500));
      }
    }
    throw new Error('请求仍在处理，稍后刷新页面查看结果');
  }
  function bindReply(value,requestId) {
    if(value&&typeof value==='object'){
      value.sourceRequestId=requestId;
      if(value.reply)value.reply.sourceRequestId=requestId;
    }
    return value;
  }
  let pendingCheck=null;
  function taskState(state,requestId,journey) {
    if(state==='COMPLETE'){$('#taskStatus').hidden=true;$('#checkTaskButton').hidden=true;return;}
    $('#taskStatus').hidden=false;$('#taskStatusText').textContent=StorefrontFlow.operationText(state);
    if(requestId)pendingCheck={requestId,journey};
    $('#checkTaskButton').hidden=!pendingCheck||state==='COMPLETE';
  }
  $('#checkTaskButton').onclick=async()=>{
    const task=pendingCheck;if(!task||task.journey!==session?.journeyId)return;
    $('#checkTaskButton').disabled=true;
    try {const value=await api('/requests/'+encodeURIComponent(task.requestId),{headers:headers()});
      if(task.journey!==session?.journeyId)return;taskState(value.state,task.requestId,task.journey);pipelineProgress?.apply(value);
      if(['COMPLETE','FAILED'].includes(value.state)){await restoreTimeline();pendingCheck=null;$('#checkTaskButton').hidden=true;}
    } catch(_){if(task.journey===session?.journeyId)taskState('UNKNOWN',task.requestId,task.journey);}
    finally{$('#checkTaskButton').disabled=false;}
  };
  async function awaitOperation(initial, journey) {
    if(initial?.requestId)taskState(initial.state,initial.requestId,journey);
    if(initial?.requestId&&initial.state==='COMPLETE'&&initial.response!=null){
      pendingCheck=null;return bindReply(initial.response,initial.requestId);
    }
    if(initial?.requestId&&['FAILED','UNKNOWN'].includes(initial.state)){
      const error=initial.response||{};
      throw Object.assign(new Error(error.message||'这次操作结果暂时无法确认，请刷新查看对话'),{code:error.code||initial.state,status:initial.httpStatus||503});
    }
    if (!initial?.requestId || !['QUEUED', 'RUNNING'].includes(initial.state)) return initial;
    for (let attempt = 0; attempt < 900; attempt++) {
      if (session?.journeyId !== journey) throw Object.assign(new Error('本次体验已结束'), { status: 410 });
      await new Promise(resolve => setTimeout(resolve, 1000));
      let current;try {current = await api('/requests/' + encodeURIComponent(initial.requestId), { headers: headers() });}
      catch(error){if(session?.journeyId===journey)taskState('UNKNOWN',initial.requestId,journey);throw error;}
      taskState(current.state,initial.requestId,journey);pipelineProgress?.apply(current);
      if (current.state === 'COMPLETE') {pendingCheck=null;return bindReply(current.response,initial.requestId);}
      if (current.state === 'FAILED' || current.state === 'UNKNOWN') {
        if(current.state==='FAILED'){pendingCheck=null;$('#checkTaskButton').hidden=true;}
        const error = current.response || {};
        throw Object.assign(new Error(error.message || '这次操作结果暂时无法确认，请刷新查看对话'), {
          code: error.code || current.state, status: current.httpStatus || 503
        });
      }
    }
    throw new Error('请求仍在处理中，结果已保存在对话里；刷新页面可以继续查看');
  }
  async function resumeOperations(operations, journey) {
    if (!operations?.length || session?.journeyId !== journey) return;
    setBusy(true);
    try {
      for (const operation of operations) {
        if (session?.journeyId !== journey) return;
        try { await awaitOperation(operation, journey); }
        catch (error) { if (session?.journeyId === journey) toast(error.message); }
      }
      if (session?.journeyId === journey) await restoreTimeline();
    } finally {
      if (session?.journeyId === journey) setBusy(false);
    }
  }
  async function requestPhotoConsent() {
    if (photoConsentGranted) return true;
    const journey = session?.journeyId;
    if (!journey) return false;
    try {
      const consent = await api(`/journeys/${encodeURIComponent(journey)}/photo-consent`, { headers: headers() });
      if (session?.journeyId !== journey) return false;
      photoConsentVersion = consent.consentVersion || '';
      $('#photoConsentNotice').textContent = consent.notice || '请先阅读本店的照片处理说明。';
      if (consent.granted) {
        photoConsentGranted = true;
        const pending = pendingPhotoFiles; pendingPhotoFiles = [];
        if (pending.length) addFiles(pending);
        return true;
      }
      $('#photoConsentCheck').checked = false;
      $('#photoConsentSubmit').disabled = true;
      if (!$('#photoConsentDialog').open) $('#photoConsentDialog').showModal();
      return false;
    } catch (error) { toast(error.message); return false; }
  }
  function resetMessages(keepScroll=false) { imageEvents.reset();backgroundBoard.reset();pipelineProgress?.reset();photoRecognition?.reset();pendingCheck=null;$('#taskStatus').hidden=true;$('#conditionCard').hidden=true;if($('#conditionDialog').open)$('#conditionDialog').close();closeImagePreview(); $('#messages').replaceChildren($('#welcome')); $('#welcome').hidden = false; messageOccurrences.clear();if(!keepScroll)chatScroll.reset();cursor = 0; pendingScenario = ''; }
  function setSession(value) {
    $('#guestLoginButton').hidden = value?.principalType !== 'GUEST';
    const previousJourney = session?.journeyId;
    session = value?.authenticated ? value : null;
    if (previousJourney !== session?.journeyId) {
      const retained=pageUpdate.restore(session?.journeyId);if(retained&&!$('#prompt').value){$('#prompt').value=retained;requestAnimationFrame(resizeComposer);}
      actionGuard.reset(); actionConfirmation.reset();
      voiceInput?.reset();
      window.StorefrontCamera?.close(); sourcePhoto = null; pendingPhotoIntent = null; pendingPhotoPurpose = 'AUTO';
      $('#currentPhotoCard').hidden = true;
      clearPhotoThumbnail(); candidateDetails.clear(); candidateDetailsLoading = null; feedbackCandidate = null;
      if ($('#candidateFeedbackDialog').open) $('#candidateFeedbackDialog').close();
      if ($('#outfitHistoryDialog').open) $('#outfitHistoryDialog').close();
      if ($('#learningDialog').open) $('#learningDialog').close();
      $('#learningList').replaceChildren(); $('#learningNotice').textContent=''; viewedCandidates.clear();
      $('#outfitHistoryList').replaceChildren();
      $('#preferenceSummaryText').textContent = '告诉我喜欢什么，或点衣服下方“不喜欢”，我会调整这次推荐。';
      busy = false; setBusy(false); activeDraft = null; photoConsentGranted = false; photoConsentVersion = '';
      pendingPhotoFiles = [];
      if ($('#photoConsentDialog').open) $('#photoConsentDialog').close();
      $('#photoConsentCheck').checked = false;
      $('#photoConsentSubmit').disabled = true;
    }
    imageQuotes.session(session?.journeyId);
    if (!session) { sessionActivity.stop(); if ($('#preferencesDialog').open) $('#preferencesDialog').close(); show('entry'); $('#identityName').textContent = '尚未开始'; $('#leaveButton').hidden = true; clearInterval(pollTimer); pollTimer = null; clearInterval(draftPollTimer); draftPollTimer = null; return; }
    if (previousJourney !== session.journeyId) sessionActivity.start(session);
    $('#storeName').textContent = session.storeName || '门店体验';
    $('#identityName').textContent = session.principalType === 'MEMBER' ? session.memberDisplayName : '游客体验';
    $('#leaveButton').hidden = false;
    $('#preferencesButton').hidden = session.principalType !== 'MEMBER';
    $('#newJourneyButton').hidden = session.principalType !== 'MEMBER';
    $('#journeyStatus').textContent = session.journeyState === 'NEW' ? '体验进行中' : session.journeyState;
    show('guide');
    void refreshPreferenceSummary();
    if (!pollTimer) pollTimer = setInterval(pollEvents, 1700);
    if (!draftPollTimer) draftPollTimer = setInterval(pollDraft, 1700);
  }
  async function boot() {
    try {
      const device = await api('/device');
      $('#storeName').textContent = device.storeName;
    } catch (_) { show('activation'); return; }
    let resumed;
    try { resumed = await api('/session'); }
    catch (_) { show('entry'); return; }
    setSession(resumed);
    if (!resumed.authenticated) return;
    const journey = resumed.journeyId;
    try { await restoreTimeline(); }
    catch (_) { toast('暂时无法读取对话记录，刷新页面可以重试'); }
    try {
      const activeRequests = await api('/requests/active', { headers: headers() });
      if (activeRequests.length) {
        toast('正在恢复未完成的操作');
        void resumeOperations(activeRequests, journey);
      }
    } catch (_) { toast('暂时无法确认后台操作状态，稍后刷新可以继续恢复'); }
    try {
      const latest = await api('/photo-drafts/latest', { headers: headers() });
      if (latest?.state === 'WAITING' || latest?.state === 'RUNNING') { activeDraft = latest; toast('已恢复正在等待或分析的照片'); }
      else if (latest?.state === 'UNKNOWN') toast('上一组照片的处理结果待确认，请稍后查看');
    } catch (_) { /* Session and restored conversation stay usable during a temporary draft-status outage. */ }
  }
  async function restoreTimeline() {
    const journey = session?.journeyId;
    const turns = await api('/timeline', { headers: headers() });
    if (!session || session.journeyId !== journey) return;
    await loadCandidateDetails();
    await refreshPersonPhoto();
    if (!session || session.journeyId !== journey) return;
    // Reconcile the whole saved timeline in one layout transaction, retaining the visible message.
    chatScroll.mutate(()=>{
      resetMessages(true);
      for (const turn of turns) message(turn.role, turn.text, turn.attachments || [], turn.actions || [], turn.meta || '',turn);
    });
    await refreshConditions();
    await photoRecognition?.refresh();
    await backgroundBoard.restore().catch(()=>{});
  }
  async function refreshPersonPhoto() {
    const journey = session?.journeyId;
    if (!journey) return null;
    try {
      const photo = await api('/person-photo', { headers: headers() });
      if (session?.journeyId !== journey) return null;
      sourcePhoto = photo;
      $('#currentPhotoCard').hidden = !photo.available;
      if (!photo.available) clearPhotoThumbnail();
      else if (photo.photoId !== photoThumbnailId && photo.imageUrl) {
        clearPhotoThumbnail();
        const response = await fetch(photo.imageUrl, { credentials: 'same-origin', cache: 'no-store', headers: headers() });
        if (response.ok) {
          const blob = await response.blob();
          if (session?.journeyId !== journey || sourcePhoto?.photoId !== photo.photoId) return null;
          clearPhotoThumbnail(); photoThumbnailUrl = URL.createObjectURL(blob); photoThumbnailId = photo.photoId;
          $('#currentPhotoThumbnail').src = photoThumbnailUrl; $('#currentPhotoPreviewButton').hidden = false;
        }
      }
      $('#currentPhotoStatus').textContent = photo.readyForTryOn
        ? '' : (photo.guidance || '试穿需要一张清晰全身照。');
      $('#currentPhotoStatus').hidden = !!photo.readyForTryOn;
      return photo;
    } catch (_) { return null; }
  }
  async function choosePhotoSource(allowReuse, purpose = 'AUTO') {
    if (!session || busy || activeDraft) { toast('当前步骤仍在处理，请稍候'); return; }
    const journey = session.journeyId;
    const photo = await refreshPersonPhoto();
    if (session?.journeyId !== journey) return;
    if (allowReuse && photo?.available) { await reuseCurrentPhoto(); return; }
    pendingPhotoPurpose = purpose;
    await openCamera();
  }
  async function openCamera() {
    if (!session || busy || activeDraft) { toast('请先完成当前步骤'); return; }
    if (!photoConsentGranted && !await requestPhotoConsent()) { pendingPhotoIntent = openCamera; return; }
    const journey = session.journeyId;
    window.StorefrontCamera.open({ onUse: async file => {
      if (session?.journeyId !== journey) return;
      selected = []; addFiles([file]); $('#composer').requestSubmit();
    }, onUpload: () => { if (session?.journeyId === journey) $('#attachButton').click(); },
      onCancel: () => { pendingPhotoPurpose = 'AUTO'; pendingScenario = ''; } });
  }
  async function reuseCurrentPhoto() {
    if (!session || busy || !sourcePhoto?.available) return;
    const journey = session.journeyId, photoId = sourcePhoto.photoId;
    message('user', '用刚才的照片继续搭配'); setBusy(true);
    try {
      const queued = await postOnce('/messages/from-current-photo', { method: 'POST', headers: headers(true), body: JSON.stringify({ photoId }) });
      const reply = await awaitOperation(queued, journey);
      if (session?.journeyId === journey) { showReply(reply); pendingScenario = ''; await refreshPersonPhoto(); }
    } catch (error) { if (session?.journeyId === journey) message('assistant', error.message); }
    finally { if (session?.journeyId === journey) setBusy(false); }
  }
  $('#cameraButton').onclick = () => { pendingScenario = ''; pendingPhotoPurpose = sourcePhoto?.available ? 'REPLACE_PERSON' : 'AUTO'; void openCamera(); };
  $('#currentPhotoPreviewButton').onclick = () => {
    if (!photoThumbnailUrl) return;
    previewItems = [{ dataUrl: photoThumbnailUrl, name: '本次照片' }]; void showPreview(0);
  };
  $('#currentPhotoRetake').onclick = () => { pendingScenario = ''; void choosePhotoSource(false, 'REPLACE_PERSON'); };
  $('#currentPhotoUpload').onclick = () => { pendingScenario = ''; pendingPhotoPurpose = 'REPLACE_PERSON'; $('#attachButton').click(); };
  function appendSafeEmphasis(node, value) {
    for (const segment of value.split(/(\*\*[^*]+\*\*)/g)) {
      if (segment.startsWith('**') && segment.endsWith('**')) {
        const strong = document.createElement('strong'); strong.textContent = segment.slice(2, -2); node.append(strong);
      } else node.append(document.createTextNode(segment));
    }
  }
  function closeImagePreview() {
    previewEpoch++;
    if ($('#imagePreviewDialog').open) $('#imagePreviewDialog').close();
    if (previewObjectUrl) URL.revokeObjectURL(previewObjectUrl);
    previewObjectUrl = '';
    $('#imagePreviewImage').removeAttribute('src');
  }
  async function showPreview(index) {
    if (!previewItems.length) return;
    const revision=++previewEpoch,journey=session?.journeyId;
    previewIndex = (index + previewItems.length) % previewItems.length;
    const item = previewItems[previewIndex];
    const source = item.previewUrl || item.dataUrl || item.url || '';
    try {
      let nextUrl = source;
      if (source.startsWith('/api/storefront/')) {
        const response = await fetch(source, { credentials: 'same-origin', cache: 'no-store', headers: headers() });
        if (!response.ok) throw new Error('图片暂时无法查看');
        nextUrl = URL.createObjectURL(await response.blob());
      }
      if(revision!==previewEpoch||journey!==session?.journeyId){if(nextUrl!==source&&nextUrl.startsWith('blob:'))URL.revokeObjectURL(nextUrl);return;}
      if (previewObjectUrl) URL.revokeObjectURL(previewObjectUrl);
      previewObjectUrl = nextUrl.startsWith('blob:') && nextUrl !== source ? nextUrl : '';
      $('#imagePreviewImage').src = nextUrl;
      $('#imagePreviewImage').alt = item.name || item.alt || '衣服细节';
      $('#imagePreviewTitle').textContent = item.name || item.alt || '衣服细节';
      $('#imagePreviewPosition').textContent = `${previewIndex + 1} / ${previewItems.length}`;
      $('#previousPreview').disabled = previewItems.length < 2;
      $('#nextPreview').disabled = previewItems.length < 2;
      if (!$('#imagePreviewDialog').open) $('#imagePreviewDialog').showModal();
      void recordLearning('VIEW', item.selectionAction, true);
    } catch (error) { if(revision===previewEpoch&&journey===session?.journeyId)toast(error.message || '图片暂时无法查看'); }
  }
  function message(role, text, attachments = [], actions = [], meta = '', placement = {}) {
    const requestId=placement.requestId||placement.sourceRequestId||'',eventId=Number(placement.eventId)||0;
    if(eventId&&[...$('#messages').children].some(n=>n.chatEventId===eventId))return;
    if(requestId&&!eventId&&[...$('#messages').children].some(n=>!n.chatEventId&&n.chatRequestId===requestId&&n.classList.contains(role)))return;
    const row = document.createElement('article'); row.className = 'message ' + role;
    const identity=JSON.stringify([role,text||'',attachments.map(a=>a.name||a.alt||'')]);
    const occurrence=messageOccurrences.get(identity)||0;messageOccurrences.set(identity,occurrence+1);
    // Optimistic user messages do not yet have a server request ID. Keep their existing
    // viewport identity during history reconciliation; request IDs only decide result placement.
    row.chatScrollKey=eventId?'event:'+eventId:identity+'#'+occurrence;
    if(role==='assistant'&&attachments.some(a=>Number(a.selectionRank)>0&&a.selectionAction))row.classList.add('has-candidate-colors');
    const avatar = document.createElement('span'); avatar.className = 'avatar'; avatar.textContent = role === 'user' ? '我' : '✦';
    row.dataset.quoteRequestId=requestId;
    const body = document.createElement('div'); body.className = 'message-body';
    const bubble = document.createElement('div'); bubble.className = 'bubble';
    let browse = null;
    const quotedViews=placement.quotes?.length?placement.quotes:placement.quote?[placement.quote]:[];
    if(quotedViews.length){const list=document.createElement('div');list.className='message-quote-list';quotedViews.forEach((view,index)=>list.append(imageQuotes.block(view,false,index+1,undefined,quotedViews)));bubble.append(list);}
    if (text) {
      const candidateItems=attachments.filter(a=>Number(a.selectionRank)>0&&a.selectionAction);
      const value=StorefrontChat.textView(text,role,{candidateCount:candidateItems.length,outfitCount:candidateItems.filter(a=>isOutfitAction(a.selectionAction)).length,hasAlternatives:candidateItems.some(a=>['INTERPRETED','APPROXIMATE','SAME_FAMILY','SECONDARY'].includes(StorefrontFlow.matchOf(a).mode))}),p=document.createElement('p');appendSafeEmphasis(p,value.preview);bubble.append(p);
      if(value.details){const details=document.createElement('details');details.className='reply-details';
        const summary=document.createElement('summary');summary.textContent='展开说明';const full=document.createElement('p');appendSafeEmphasis(full,value.details);details.append(summary,full);bubble.append(details);}
    }
    if (attachments.length) {
      const gallery = document.createElement('div'); gallery.className = 'bubble-images';
      const grouped={primary:[],secondary:[]};
      for (const [index, item] of attachments.entries()) {
        const rank = Number(item.selectionRank) || 0;
        const selectable = role === 'assistant' && rank > 0 && item.selectionAction;
        const card = document.createElement('div'); card.className = 'candidate-card';
        const preview = document.createElement('button'); preview.type = 'button'; preview.className = 'candidate-preview';
        preview.setAttribute('aria-label', `放大查看第 ${index + 1} 张图片`);
        preview.onclick = () => { previewItems = attachments; void showPreview(index); };
        const img = document.createElement('img');
        const source = item.dataUrl || item.url || '';
        if (source.startsWith('/api/storefront/timeline-assets/')) {
          fetch(source, { credentials: 'same-origin', cache: 'no-store', headers: headers() })
            .then(response => { if (!response.ok) throw new Error('图片暂时不可用'); return response.blob(); })
            .then(blob => { img.src = URL.createObjectURL(blob); img.onload = () => URL.revokeObjectURL(img.src); })
            .catch(() => { img.alt = '图片暂时不可用，请刷新重试'; });
        } else img.src = source;
        img.alt = item.name || item.alt || '穿搭图片'; img.loading = 'lazy';
        preview.append(img);
        card.append(preview);
        if(item.mediaType?item.mediaType.startsWith('image/'):!!source){
          const quoteButton=imageQuotes.button(()=>({requestId:row.dataset.quoteRequestId,role,index,eventId}));
          quoteButton.disabled=!requestId||!!placement.quote||!!placement.quotes?.length;
          card.append(quoteButton);
        }
        if (selectable && isOutfitAction(item.selectionAction)) {
          card.classList.add('outfit-card');
          const caption=document.createElement('span');caption.className='candidate-caption';caption.textContent=`第 ${rank} 套 · ${item.name || '整套搭配'}`;
          const controls=document.createElement('div');controls.className='candidate-controls';
          const select=document.createElement('button');select.type='button';select.className='candidate-select';select.textContent='选这套';
          select.setAttribute('aria-label',`选择第 ${rank} 套：${item.name || '整套搭配'}`);
          select.onclick=()=>selectCandidate(item.selectionAction,rank);controls.append(select);card.append(caption,controls);
        } else if (selectable) {
          const footer = document.createElement('div'); footer.className = 'candidate-footer';
          const caption = document.createElement('span'); caption.className = 'candidate-caption'; caption.textContent = `${rank} · ${StorefrontColors.productName(item.name)}`;
          const select = document.createElement('button'); select.type = 'button'; select.className = 'candidate-select';
          select.textContent = '选这件'; select.title = `选择第 ${rank} 件`;
          select.setAttribute('aria-label', `选择第 ${rank} 件：${item.name || '候选衣服'}`);
          select.onclick = () => selectCandidate(item.selectionAction, rank);
          footer.append(caption); card.append(footer);
          const choiceReason=document.createElement('p');choiceReason.className='candidate-choice-reason';choiceReason.textContent=StorefrontColors.reason(null,StorefrontFlow.matchOf(item));card.append(choiceReason);
          const colorPanel=document.createElement('div');colorPanel.className='candidate-color-panel';colorPanel.hidden=true;card.append(colorPanel);
          const details=document.createElement('details');details.className='candidate-details';details.hidden=true;
          const summary=document.createElement('summary');summary.textContent='详情';details.append(summary);
          const attrs = document.createElement('div'); attrs.className = 'candidate-tags'; details.append(attrs);
          const reason = document.createElement('p'); reason.className = 'candidate-explanation'; details.append(reason);
          const material = document.createElement('p'); material.className = 'candidate-material'; details.append(material);card.append(details);
          const addDetails = () => {
            if (!card.isConnected) return;
            const info = candidateDetails.get(candidateKey(item.selectionAction));
            if (info?.displayName) {
              item.name = info.displayName;
              const name=StorefrontColors.productName(info.displayName);
              caption.textContent = `${rank} · ${name}`;
              img.alt = name;
              select.setAttribute('aria-label', `选择第 ${rank} 件：${name}`);
            }
            attrs.replaceChildren();
            for (const attr of info?.attributes || []) { const tag = document.createElement('span'); tag.className = 'candidate-tag'; tag.textContent = attr.label; attrs.append(tag); }
            const match=StorefrontFlow.matchOf(item,info);
            choiceReason.textContent=StorefrontColors.reason(info,match);
            reason.textContent = match?.difference || info?.explanation || ''; material.textContent = info?.materialNotice || '';
            details.hidden=!(info?.attributes?.length||reason.textContent||info?.materialNotice);
            window.StorefrontColors?.render(colorPanel,info,match);
          };
          if (candidateDetails.has(candidateKey(item.selectionAction))) queueMicrotask(addDetails);
          else void loadCandidateDetails().then(addDetails);
          const controls = document.createElement('div'); controls.className = 'candidate-controls'; controls.append(select);
          if (['CATALOG_CANDIDATE', 'EXTERNAL_COMPANION', 'TEMPORARY_EXTERNAL_CANDIDATE'].includes(item.selectionAction.type)) {
            const feedback=document.createElement('details');feedback.className='candidate-feedback';
            const feedbackTitle=document.createElement('summary');feedbackTitle.textContent='反馈';feedback.append(feedbackTitle);
            const feedbackOptions=document.createElement('div');feedbackOptions.className='candidate-feedback-options';
            const dislike = document.createElement('button'); dislike.type = 'button'; dislike.className = 'candidate-dislike';
            dislike.textContent = '不喜欢'; dislike.onclick = () => {feedback.open=false;openCandidateFeedback(item);}; feedbackOptions.append(dislike);
            const like=document.createElement('button');like.type='button';like.className='candidate-like';like.textContent='喜欢';
            like.onclick=async()=>{if(busy){toast('当前步骤仍在处理');return;}like.disabled=true;await recordLearning('LIKE',item.selectionAction);like.disabled=false;feedback.open=false;};feedbackOptions.prepend(like);feedback.append(feedbackOptions);controls.append(feedback);
          }
          card.append(controls);
        }
        const match=StorefrontFlow.matchOf(item,candidateDetails.get(candidateKey(item.selectionAction)));
        card.dataset.colorMode=match.mode||'UNSPECIFIED';
        grouped[match.mode==='SECONDARY'?'secondary':'primary'].push(card);
      }
      for(const key of ['primary','secondary']) {
        const cards=grouped[key];if(!cards.length)continue;
        if(key==='secondary'){const heading=document.createElement('p');heading.className='color-group-heading';heading.textContent=`含目标色点缀 · ${cards.length} 件`;gallery.append(heading);}
        for(const card of cards){card.dataset.colorGroup=key;gallery.append(card);}
      }
      bubble.append(gallery);
      if(role==='assistant'&&attachments.some(a=>['CATALOG_CANDIDATE','EXTERNAL_COMPANION','TEMPORARY_EXTERNAL_CANDIDATE'].includes(a.selectionAction?.type))){
        const source=document.createElement('p');source.className='gallery-source';source.textContent='图集参考款';bubble.append(source);
      }
      if (role === 'assistant' && attachments.some(item =>
          ['CATALOG_CANDIDATE', 'EXTERNAL_COMPANION', 'TEMPORARY_EXTERNAL_CANDIDATE'].includes(item.selectionAction?.type))) {
        $('#messages').querySelectorAll('.browse-actions button').forEach(button => { button.disabled = true; });
        browse = document.createElement('div'); browse.className = 'browse-actions';
        const history=document.createElement('details');history.className='workflow-more';const historyTitle=document.createElement('summary');historyTitle.textContent='回看';history.append(historyTitle);
        for (const [id, label] of [['MORE_OPTIONS', '推荐新一批'], ['PREVIOUS_BATCH', '回看上一批'], ['NEXT_BATCH', '回看下一批']]) {
          const button = document.createElement('button'); button.type = 'button'; button.textContent = label;
          button.onclick = () => runAction(id, label,true,requestId);if(id==='MORE_OPTIONS')browse.append(button);else history.append(button);
        }
        browse.append(history);
      }
    }
    body.append(bubble);
    if (browse) body.append(browse);
    if (actions.length) {
      const actionRow = document.createElement('div'); actionRow.className = 'workflow-actions';
      const presentation = StorefrontActions.present(StorefrontPhoto.actions(actions, sourcePhoto).filter(action =>
        !action.id.startsWith('FEEDBACK_SAVE|') || session?.principalType === 'MEMBER'), !!browse);
      const more = document.createElement('details'); more.className = 'workflow-more';
      const summary = document.createElement('summary'); summary.textContent = '更多操作'; more.append(summary);
      for (const action of [...presentation.visible, ...presentation.more]) {
        const label = action.label;
        const button = document.createElement('button'); button.type = 'button';
        button.className = 'workflow-action' + (action.primary ? ' is-primary' : '');
        button.textContent = label; button.onclick = () => runAction(action.id, label,true,requestId);
        if (presentation.visible.includes(action)) actionRow.append(button); else more.append(button);
      }
      if (more.children.length > 1) actionRow.append(more);
      if (presentation.visible.length || presentation.more.length) body.append(actionRow);
    }
    row.append(avatar, body);
    chatScroll.mutate(()=>{$('#welcome').hidden=true;StorefrontEvents.place($('#messages'),row,{requestId,eventId});},{follow:role==='user'});
    return row;
  }
  const presentationReports=new Set();
  function reportPresentation(reply,state){
    const requestId=reply?.requestId||reply?.sourceRequestId;if(!session||!requestId)return;
    const key=session.journeyId+':'+requestId+':'+state;if(presentationReports.has(key))return;presentationReports.add(key);
    if(presentationReports.size>200)presentationReports.delete(presentationReports.values().next().value);
    void api('/decisions/'+encodeURIComponent(requestId)+'/presentation',{method:'POST',headers:headers(true),body:JSON.stringify({state,cardCount:(reply.attachments||[]).length,clientVersion:'or-diagnostics-1'})}).catch(()=>{});
  }
  function showReply(reply, actions = null) {
    try {message('assistant', reply.text || '', reply.attachments || [], actions || reply.actions || [], reply.kind || '',reply);reportPresentation(reply,'RENDERED');}
    catch(error){reportPresentation(reply,'RENDER_FAILED');throw error;}
    void refreshPreferenceSummary();
  }
  function setBusy(value) { if(value)taskState('SUBMITTING');else if(!pendingCheck && $('#taskStatusText').textContent===StorefrontFlow.operationText('SUBMITTING'))$('#taskStatus').hidden=true;busy = value; $('#sendButton').disabled = value||!!voiceInput?.active(); $('#sendButton').textContent = value ? '处理中…' : '发送'; if(!value&&session)void photoRecognition?.refresh(true); }
  async function createPhotoDraft(files) {
    if (!photoConsentGranted) { void requestPhotoConsent(); return false; }
    if (activeDraft || busy) { toast('上一组照片仍在等待或处理中'); return false; }
    const journey = session?.journeyId;
    const purpose = pendingPhotoPurpose;
    const form = new FormData(); form.append('photoPurpose', purpose); files.forEach(file => form.append('images', file, file.name));
    setBusy(true);
    try {
      const draft = await postOnce('/photo-drafts', { method: 'POST', headers: headers(), body: form });
      if (session?.journeyId !== journey) return false;
      activeDraft = draft;
      pendingPhotoPurpose = 'AUTO';
      const tryOnPhoto = ['TRY_ON_SELECTED_OUTFIT', 'TRY_ON_TEMPORARY_OUTFIT', 'TRY_ON_SINGLE'].includes(draft.workflowAction);
      message('user', tryOnPhoto ? '全身照（用于试穿当前搭配）' : purpose === 'REPLACE_PERSON' ? '更换本次试穿照片' : '照片已收到，12 秒内可补充文字', files.map(file => ({ dataUrl: URL.createObjectURL(file), name: file.name })));
      toast(tryOnPhoto ? '全身照已收到，正在继续当前搭配的试穿' : purpose !== 'AUTO' ? '正在更新本次试穿照片' : '照片已保存，12 秒内补充文字会一起分析');
      return true;
    } catch (error) { if (session?.journeyId === journey) toast(error.message); return false; }
    finally { if (session?.journeyId === journey) setBusy(false); }
  }
  async function appendDraftText(text) {
    if (!activeDraft) return false;
    const journey = session?.journeyId;
    try {
      await api('/photo-drafts/' + encodeURIComponent(activeDraft.id) + '/text',
        { method: 'POST', headers: headers(true), body: JSON.stringify({ text }) });
      if (session?.journeyId === journey) toast('已将文字和照片合并分析');
      return true;
    } catch (error) { if (session?.journeyId === journey) toast(error.message); return false; }
  }
  async function pollDraft() {
    if (!session || !activeDraft) return;
    const journey = session.journeyId;
    const draftId = activeDraft.id;
    try {
      const current = await api('/photo-drafts/' + encodeURIComponent(draftId), { headers: headers() });
      if (session?.journeyId !== journey || activeDraft?.id !== draftId) return;
      if (current.state === 'COMPLETE' || current.state === 'UNKNOWN' || current.state === 'ABANDONED') {
        activeDraft = null;
        await restoreTimeline();
        if (current.state !== 'COMPLETE') toast('照片处理结果待确认，请稍后重试');
      }
    } catch (_) { /* A temporary network failure does not erase the durable draft. */ }
  }
  async function send(text, files = [], scenarioId = '') {
    if (!session) { toast('请先开始本次体验'); return false; }
    const quotes=imageQuotes.current();
    if(!imageQuotes.ready()){toast('图片还在引用中，请稍候再发送');return false;}
    if ((files.length||quotes) && !photoConsentGranted && !await requestPhotoConsent()) return false;
    if(quotes!==imageQuotes.current()){toast('引用图片已更新，请确认后重新发送');return false;}
    if (busy) { toast('上一条消息仍在处理，请稍候'); return false; }
    const journey = session.journeyId;
    if (activeDraft) { toast('上一组照片仍在等待或处理中'); return false; }
    if(quotes&&!text){toast('引用后请写下你想找什么，或想怎么修改');$('#prompt').focus();return false;}
    if(quotes&&files.length){toast('请先发送引用要求，再上传新照片');return false;}
    if (!text && !files.length && !scenarioId) return false;
    if ((scenarioId.startsWith('MATCH_') || scenarioId === 'MY_CLOTHES') && !files.length) { toast('请先上传你要搭配的衣服照片'); return false; }
    const labels = { TOPS:'我想挑上衣', BOTTOMS:'我想挑下装', MATCH_TOP:'用这件上衣搭配下装', MATCH_BOTTOM:'用这件下装搭配上衣', MY_CLOTHES:'用我的衣服搭配' };
    const userRow=message('user', text || labels[scenarioId] || '请看这些照片', files.map(file => ({ dataUrl: URL.createObjectURL(file), name: file.name })),[], '',{quotes});
    const form = new FormData(); form.append('text', text); form.append('photoPurpose', files.length ? pendingPhotoPurpose : 'AUTO'); if (scenarioId) form.append('scenarioId', scenarioId); files.forEach(file => form.append('images', file, file.name));
    if(quotes?.length)form.append('imageQuotes',JSON.stringify(quotes.map(q=>q.selector)));
    setBusy(true);
    try { const queued = await postOnce('/messages', { method: 'POST', headers: headers(), body: form }); if(userRow&&(queued.requestId||queued.sourceRequestId)){userRow.dataset.quoteRequestId=queued.requestId||queued.sourceRequestId;userRow.querySelectorAll('.quote-image-button').forEach(b=>b.disabled=false);} pendingPhotoPurpose = 'AUTO'; const reply = await awaitOperation(queued, journey); if (session?.journeyId === journey) { await refreshPersonPhoto(); showReply(reply);if(quotes&&imageQuotes.current()===quotes)imageQuotes.clear();return true; } return false; }
    catch (error) { if (session?.journeyId === journey) message('assistant', error.message); return false; }
    finally { if (session?.journeyId === journey) setBusy(false); }
  }
  async function selectCandidate(action, rank) {
    if (busy) { toast('当前步骤仍在处理'); return; }
    const journey = session?.journeyId;
    backgroundBoard.selecting();
    message('user', `选择第 ${rank} ${isOutfitAction(action)?'套搭配':'件候选'}`); setBusy(true);
    try { const queued = await postOnce('/actions/select', { method: 'POST', headers: headers(true), body: JSON.stringify({ action }) }); const result = await awaitOperation(queued, journey); if (session?.journeyId === journey) { result.reply ? showReply(result.reply, result.nextActions || []) : message('assistant', result.message || '已选中', [], result.nextActions || [],'',result); if(result.accepted)backgroundBoard.selected(result.backgroundRequestId);else backgroundBoard.resume(); } }
    catch (error) { if (session?.journeyId === journey) { message('assistant', error.message); backgroundBoard.resume(); } }
    finally { if (session?.journeyId === journey) setBusy(false); }
  }
  async function runAction(actionId, label, echo = true,sourceRequestId='') {
    actionId = StorefrontPhoto.resolveAction(actionId, sourcePhoto);
    if (actionId === 'RETAKE_PERSON_PHOTO') { pendingScenario = ''; void choosePhotoSource(false, 'REPLACE_PERSON'); return; }
    if (actionId.startsWith('CLAIM_GUEST|')) {
      if (busy || !session) return;
      setBusy(true);
      try { const result = await api('/guest-feedback/claim', { method: 'POST', headers: headers(true), body: JSON.stringify({ ticket: actionId.split('|')[1] }) });
        message('assistant', result.claimed ? `已将刚才的 ${result.claimed} 条反馈保存到你的账号，后续推荐会参考。` : '这次体验的反馈已经认领过了。'); await refreshPreferenceSummary();
      } catch (error) { toast(error.message); } finally { setBusy(false); }
      return;
    }
    if (busy) return;
    if (actionId.startsWith('FEEDBACK_UNDO|') || actionId.startsWith('FEEDBACK_SAVE|') || actionId.startsWith('FEEDBACK_WITHDRAW|')) {
      return submitFeedback({ mode: actionId.startsWith('FEEDBACK_WITHDRAW|') ? 'WITHDRAW' : actionId.startsWith('FEEDBACK_SAVE|') ? 'SAVE' : 'UNDO', feedbackId: actionId.split('|')[1] }, label);
    }
    let uploadRequested = false, followUp = '',followUpSource='';
    const journey = session?.journeyId;
    setBusy(true);
    try {
      const payload=await actionGuard.prepare(actionId,sourceRequestId);
      if(!payload||session?.journeyId!==journey)return;
      if(echo)message('user',payload.confirmHistorical?'确认之前的搭配：'+label:label);
      const queued = await postOnce('/actions/workflow', { method: 'POST', headers: headers(true), body: JSON.stringify(payload) }); const result = await awaitOperation(queued, journey); if (session?.journeyId === journey) { uploadRequested = result.accepted && ['TRY_ON_PHOTO', 'REPLACE_TRY_ON_PHOTO'].includes(actionId);followUp=StorefrontChat.followUp(actionId,result);followUpSource=result.sourceRequestId||'';if(!followUp){result.reply ? showReply(result.reply, result.actions || []) : message('assistant', result.message || '已完成', [], result.actions || [],'',result);} } }
    catch (error) { if (session?.journeyId === journey) {if(error.code==='CLIENT_REFRESH_REQUIRED')toast(error.message);else message('assistant', error.message);} }
    finally { if (session?.journeyId === journey) { setBusy(false);if(actionId.startsWith('VISUAL_EDIT|'))void refreshConditions(); if (uploadRequested) { $('#prompt').placeholder = '拍摄或上传全身照，继续试穿…'; pendingScenario = ''; void choosePhotoSource(false, 'TRY_ON'); } } }
    if(followUp&&session?.journeyId===journey)await runAction(followUp,'按新条件找款',false,followUpSource);
  }
  async function pollEvents() {
    void backgroundBoard.poll().catch(()=>{});
    if(session){const journey=session.journeyId;void api('/requests/active',{headers:headers()}).then(ops=>{if(session?.journeyId===journey)for(const op of ops)pipelineProgress?.apply(op);}).catch(()=>{});}
    if(session)void photoRecognition?.refresh();
    if (!session || polling) return;
    polling = true;
    const journey = session.journeyId;
    try {
      await imageEvents.poll();
    } catch (error) {
      if (session?.journeyId === journey && (error.status === 403 || error.status === 401)) await sessionActivity.confirm();
    } finally { polling = false; }
  }
  window.addEventListener('online',()=>void pollEvents());
  document.addEventListener('visibilitychange',()=>{if(!document.hidden)void pollEvents();});
  function renderPreviews() {
    const box = $('#previews'); box.replaceChildren(); box.hidden = !selected.length;
    selected.forEach((file, index) => { const item = document.createElement('div'); item.className = 'preview-item'; const img = document.createElement('img'); img.src = URL.createObjectURL(file); img.onload = () => URL.revokeObjectURL(img.src); const remove = document.createElement('button'); remove.type = 'button'; remove.textContent = '×'; remove.onclick = () => { selected.splice(index, 1); renderPreviews(); }; item.append(img, remove); box.append(item); });
  }
  function addFiles(files) {
    if(imageQuotes.current()){toast("本次已引用图片，请先发送或取消引用");return;}
    if (!photoConsentGranted) { pendingPhotoFiles.push(...files); void requestPhotoConsent(); return; }
    let total = selected.reduce((sum, file) => sum + file.size, 0);
    for (const file of files) {
      if (!['image/jpeg', 'image/png', 'image/webp'].includes(file.type)) { toast('仅支持 JPEG、PNG、WebP 照片'); continue; }
      if (file.size > 5 * 1024 * 1024 || total + file.size > 10 * 1024 * 1024 || selected.length >= 12) { toast('照片超过数量或大小限制'); continue; }
      selected.push(file); total += file.size;
    }
    renderPreviews();
  }
  $('#activationForm').onsubmit = async event => { event.preventDefault(); try { const device = await api('/device/activate', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ activationToken: $('#activationToken').value.trim() }) }); $('#activationToken').value = ''; $('#storeName').textContent = device.storeName; show('entry'); } catch (error) { toast(error.message); } };
  $('#guestButton').onclick = async () => { try { setSession(await api('/sessions/guest', { method: 'POST' })); resetMessages(); } catch (error) { toast(error.message); } };
  function account(next) { mode = next; $('#accountTitle').textContent = next === 'login' ? '会员登录' : '注册会员'; $('#accountSubmit').textContent = next === 'login' ? '登录' : '注册并开始'; $('#displayNameField').hidden = next === 'login'; $('#password').autocomplete = next === 'login' ? 'current-password' : 'new-password'; show('account'); }
  $('#showLogin').onclick = () => account('login'); $('#showRegister').onclick = () => account('register'); $('#backToEntry').onclick = () => show('entry');
  $('#guestLoginButton').onclick = () => account('login');
  $('#accountForm').onsubmit = async event => { event.preventDefault(); const data = { loginName: $('#loginName').value.trim(), password: $('#password').value }; if (mode === 'register') data.displayName = $('#displayName').value.trim(); try {
    setSession(await api('/members/' + mode, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(data) }));
    $('#accountForm').reset(); resetMessages();
    const offers = await api('/guest-feedback/offer', { headers: headers() });
    for (const offer of offers) {
      message('assistant', '刚才游客体验的反馈还在。是否保存到你的账号？', [], [{ id: 'CLAIM_GUEST|' + offer.ticket, label: offer.label }]);
    }
  } catch (error) { toast(error.message); } };
  $('#leaveButton').onclick = async () => { if (busy || !session) return; try { await api(`/journeys/${encodeURIComponent(session.journeyId)}/end`, { method: 'POST', headers: headers() }); if (session.principalType === 'MEMBER') await api('/sessions/logout', { method: 'POST', headers: headers() }); session = null; selected = []; renderPreviews(); resetMessages(); setSession(null); toast('本次体验已结束'); } catch (error) { toast(error.message); } };
  $('#newJourneyButton').onclick = async () => { if (busy || session?.principalType !== 'MEMBER') return; try { setSession(await api('/journeys', { method: 'POST', headers: headers() })); resetMessages(); toast('新任务已开始'); } catch (error) { toast(error.message); } };
  async function openPreferences() {
    try {
      const profile = await api('/preferences');
      const summary = [profile.styleSummary && `风格：${profile.styleSummary}`,
        profile.budgetMin != null || profile.budgetMax != null ? `预算：${profile.budgetMin ?? '未设下限'}–${profile.budgetMax ?? '未设上限'}` : '',
        profile.commonOccasions?.length ? `常见场景：${profile.commonOccasions.join('、')}` : ''].filter(Boolean);
      $('#profileSummary').textContent = summary.join(' · ') || '还没有填写个人风格资料。';
      const list = $('#preferencesList'); list.replaceChildren();
      if (!profile.preferences?.length) { const empty = document.createElement('p'); empty.className = 'preference-empty'; empty.textContent = '暂无已记录的偏好。'; list.append(empty); }
      for (const item of profile.preferences || []) {
        const row = document.createElement('div'); row.className = 'preference-item';
        const label = document.createElement('span'); label.textContent = `${item.scopeLabel || '所有类别'} · ${item.polarity === 'NEGATIVE' ? '少推荐' : '偏好'} · ${item.label || item.valueCode}`;
        const remove = document.createElement('button'); remove.type = 'button'; remove.textContent = '删除';
        remove.onclick = async () => { try { await api('/preferences', { method: 'DELETE', headers: headers(true), body: JSON.stringify(item) }); row.remove(); toast('已删除这条偏好'); await refreshPreferenceSummary(); } catch (error) { toast(error.message); } };
        row.append(label, remove); list.append(row);
      }
      const changes = await api('/preference-changes', { headers: headers() });
      for (const change of changes) {
        const row = document.createElement('div'); row.className = 'preference-row';
        const label = document.createElement('span'); label.textContent = '近期记忆变更 · ' + change.createdAt;
        const revert = document.createElement('button'); revert.className = 'secondary'; revert.textContent = '撤回这次变更';
        const requestId = crypto.randomUUID();
        revert.onclick = async () => { try { await api('/preference-changes/revert', { method: 'POST', headers: headers(true), body: JSON.stringify({ id: String(change.id), requestId }) }); row.remove(); await refreshPreferenceSummary(); toast('已撤回，请重新打开查看当前偏好'); } catch(error) { toast(error.message); } };
        row.append(label, revert); list.append(row);
      }
      $('#preferencesDialog').showModal();
    } catch (error) { toast(error.message); }
  }
  $('#preferencesButton').onclick = openPreferences;
  $('#learningButton').onclick = () => void openInsights(false);
  $('#executionButton').onclick = () => void openInsights(true);
  $('#closeLearning').onclick = () => $('#learningDialog').close();
  $('#closePreferences').onclick = () => $('#preferencesDialog').close();
  $('#closeImagePreview').onclick = closeImagePreview;
  $('#imagePreviewDialog').addEventListener('close', closeImagePreview);
  $('#previousPreview').onclick = () => { void showPreview(previewIndex - 1); };
  $('#nextPreview').onclick = () => { void showPreview(previewIndex + 1); };
  $('#imagePreviewDialog').onkeydown = event => {
    if (event.key === 'ArrowLeft') { event.preventDefault(); void showPreview(previewIndex - 1); }
    if (event.key === 'ArrowRight') { event.preventDefault(); void showPreview(previewIndex + 1); }
  };
  document.querySelectorAll('[data-scenario]').forEach(button => button.onclick = () => {
    const id = button.dataset.scenario;
    if (id.startsWith('MATCH_') || id === 'MY_CLOTHES') { if (busy || activeDraft) { toast('当前照片仍在处理，请稍候'); return; } pendingScenario = id; $('#prompt').placeholder = '拍下现在这身，我会识别衣服，再帮你选配套单品…'; void choosePhotoSource(true); }
    else { pendingScenario = ''; void send('', [], id); }
  });
  $('#photoConsentCheck').onchange = () => { $('#photoConsentSubmit').disabled = !$('#photoConsentCheck').checked; };
  $('#photoConsentCancel').onclick = () => { pendingPhotoFiles = []; pendingPhotoIntent = null; pendingPhotoPurpose = 'AUTO'; $('#photoConsentCheck').checked = false; $('#photoConsentDialog').close(); };
  $('#photoConsentForm').onsubmit = async event => {
    event.preventDefault();
    if (!session || !photoConsentVersion || !$('#photoConsentCheck').checked) return;
    const journey = session.journeyId;
    try {
      const consent = await api(`/journeys/${encodeURIComponent(journey)}/photo-consent`, {
        method: 'POST', headers: headers(true), body: JSON.stringify({ consentVersion: photoConsentVersion, granted: true })
      });
      if (session?.journeyId !== journey) return;
      photoConsentGranted = !!consent.granted;
      $('#photoConsentDialog').close(); $('#photoConsentCheck').checked = false; $('#photoConsentSubmit').disabled = true;
      const pending = pendingPhotoFiles; pendingPhotoFiles = [];
      if (pending.length) addFiles(pending);
      const intent = pendingPhotoIntent; pendingPhotoIntent = null;
      if (intent) intent();
      else toast(pending.length ? '授权已记录，拖入的照片已加入预览，请确认后发送' : '授权已记录；可以拍照或上传已有照片');
    } catch (error) { toast(error.message); }
  };
  $('#attachButton').onclick = async () => {
    if (!session) { toast('请先开始本次体验'); return; }
    if (!photoConsentGranted && !await requestPhotoConsent()) { pendingPhotoIntent = () => $('#imageInput').click(); return; }
    $('#imageInput').multiple = pendingPhotoPurpose === 'AUTO';
    $('#imageInput').click();
  };
  $('#imageInput').onchange = event => {
    const files = [...event.target.files];
    if (pendingPhotoPurpose !== 'AUTO') selected = [];
    addFiles(files); event.target.value = '';
    if (files.length && pendingPhotoPurpose !== 'AUTO' && selected.length) $('#composer').requestSubmit();
  };
  $('#imageInput').addEventListener('cancel', () => { pendingPhotoPurpose = 'AUTO'; });
  $('#composer').onsubmit = async event => {
    event.preventDefault();
    if(voiceInput?.active()){await voiceInput.stop();return;}
    voiceInput?.reset();
    const text = $('#prompt').value.trim(); const files = [...selected];
    if (!text && !files.length && !pendingScenario && !activeDraft) return;
    if (files.length && !text && !pendingScenario) {
      if (await createPhotoDraft(files)) { selected = []; renderPreviews(); }
      return;
    }
    if (activeDraft && text && !files.length && !pendingScenario) {
      if (await appendDraftText(text)) {$('#prompt').value = '';resizeComposer();}
      return;
    }
    const sent = await send(text, files, pendingScenario);
    if (sent) { $('#prompt').value = '';resizeComposer(); $('#prompt').placeholder = '说说你想找什么，也可以拖入照片…'; pendingScenario = ''; selected = []; renderPreviews(); }
  };
  $('#prompt').onkeydown = event => { if (event.key === 'Enter' && !event.shiftKey && !event.isComposing && event.keyCode!==229) { event.preventDefault(); $('#composer').requestSubmit(); } };
  $('#prompt').addEventListener('input',resizeComposer);
  window.addEventListener('resize',resizeComposer);
  requestAnimationFrame(resizeComposer);
  const zone = $('#dropZone'); const hasFiles = event => [...(event.dataTransfer?.types || [])].includes('Files');
  zone.ondragenter = event => { if (hasFiles(event)) { event.preventDefault(); dragDepth++; $('#dropOverlay').hidden = false; } };
  zone.ondragover = event => { if (hasFiles(event)) event.preventDefault(); };
  zone.ondragleave = event => { if (hasFiles(event)) { event.preventDefault(); dragDepth = Math.max(0, dragDepth - 1); if (!dragDepth) $('#dropOverlay').hidden = true; } };
  zone.ondrop = event => { if (hasFiles(event)) { event.preventDefault(); dragDepth = 0; $('#dropOverlay').hidden = true; addFiles([...event.dataTransfer.files]); } };
  document.ondragover = event => { if (hasFiles(event)) event.preventDefault(); };
  document.ondrop = event => { if (hasFiles(event) && !zone.contains(event.target)) event.preventDefault(); };
  voiceInput=StorefrontVoice.mount({button:$('#voiceButton'),input:$('#prompt'),status:$('#voiceStatus'),cancel:$('#voiceCancel'),
    owner:()=>session?.journeyId,busy:()=>busy,notice:toast,onChange:active=>{$('#sendButton').disabled=busy||active;},
    getStatus:()=>api('/speech/status',{headers:headers()}),
    transcribe:async(blob,signal)=>{
      const form=new FormData();form.append('audio',blob,'speech.webm');
      const response=await fetch('/api/storefront/speech/transcribe',{method:'POST',credentials:'same-origin',headers:headers(),body:form,signal:AbortSignal.any([signal,AbortSignal.timeout(50000)])});
      const result=await response.json().catch(()=>({}));
      if(!response.ok)throw Object.assign(new Error(result.message||'本地识别暂未完成，点麦克风重试'),{status:response.status});return result;
    }});
  window.addEventListener('pagehide',()=>voiceInput?.reset());
  void boot();
})();
