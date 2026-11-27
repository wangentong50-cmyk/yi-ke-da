(() => {
  const messages = document.querySelector('#messages');
  const welcome = document.querySelector('#welcome');
  const form = document.querySelector('#composer');
  const chatPanel = document.querySelector('.chat-panel');
  const dropOverlay = document.querySelector('#dropOverlay');
  const prompt = document.querySelector('#prompt');
  const input = document.querySelector('#imageInput');
  const preview = document.querySelector('#preview');
  const sendButton = document.querySelector('#sendButton');
  const voiceButton = document.querySelector('#voiceButton');
  const selectionToggle = document.querySelector('#selectionToggle');
  const toast = document.querySelector('#toast');
  let csrf = '';
  let sessionInitialization = null;
  let chosen = [];
  let eventCursor = 0;
  let sending = false;
  let dragDepth = 0;
  let clickToSelect = localStorage.getItem('ykd.local-chat.click-to-select') !== 'false';

  const MAX_IMAGES = 12;
  const MAX_IMAGE_BYTES = 5 * 1024 * 1024;
  const MAX_TOTAL_BYTES = 10 * 1024 * 1024;

  const sayToast = (text) => {
    toast.textContent = text;
    toast.classList.add('show');
    window.setTimeout(() => toast.classList.remove('show'), 2600);
  };
  const renderSelectionToggle = () => {
    selectionToggle.textContent = `点选衣服：${clickToSelect ? '开' : '关'}`;
    selectionToggle.setAttribute('aria-pressed', String(clickToSelect));
    document.querySelectorAll('.candidate-card').forEach((card) => {
      card.setAttribute('aria-disabled', String(!clickToSelect));
    });
  };
  const scrollDown = () => { messages.scrollTop = messages.scrollHeight; };
  const addMessage = (role, text, images = [], kind = '', actions = []) => {
    welcome.hidden = true;
    const row = document.createElement('article');
    row.className = `message ${role}`;
    const avatar = document.createElement('div');
    avatar.className = 'avatar';
    avatar.textContent = role === 'user' ? '我' : '✦';
    const body = document.createElement('div');
    body.className = 'message-body';
    const bubble = document.createElement('div');
    bubble.className = 'bubble';
    if (text) {
      const paragraph = document.createElement('p');
      paragraph.textContent = text;
      bubble.append(paragraph);
    }
    if (images.length) {
      const gallery = document.createElement('div');
      gallery.className = 'bubble-images';
      images.forEach((image) => {
        const selectionRank = Number(image.selectionRank) || 0;
        const selectable = role === 'assistant' && selectionRank > 0 && image.selectionAction;
        const candidateName = String(image.name || '').trim();
        const card = selectable ? document.createElement('button') : null;
        if (card) {
          card.type = 'button';
          card.className = 'candidate-card';
          card.dataset.selectionRank = String(selectionRank);
          card.dataset.selectionAction = JSON.stringify(image.selectionAction);
          card.setAttribute('aria-disabled', String(!clickToSelect));
          card.title = candidateName
            ? `选择第${selectionRank}件：${candidateName}`
            : `选择第${selectionRank}件并继续对话`;
        }
        let imageElement = null;
        if (image.url) {
          const img = document.createElement('img');
          img.src = image.url;
          img.alt = image.alt || '会话图片';
          img.loading = 'lazy';
          imageElement = img;
        } else if (image.dataUrl) {
          const img = document.createElement('img');
          img.src = image.dataUrl;
          img.alt = image.name || '会话图片';
          img.loading = 'lazy';
          imageElement = img;
        }
        if (imageElement) {
          if (card) {
            const caption = document.createElement('span');
            caption.className = 'candidate-caption';
            caption.textContent = candidateName
              ? `${candidateName} · 点击选择`
              : `选择第${selectionRank}件`;
            card.append(imageElement, caption);
            gallery.append(card);
          } else gallery.append(imageElement);
        }
      });
      bubble.append(gallery);
    }
    if (role === 'assistant' && actions.length) {
      const actionRow = document.createElement('div');
      actionRow.className = 'workflow-actions';
      actions.forEach((action) => {
        if (!action?.id || !action?.label) return;
        const button = document.createElement('button');
        button.type = 'button';
        button.className = 'workflow-action';
        button.dataset.actionId = action.id;
        button.textContent = action.label;
        actionRow.append(button);
      });
      if (actionRow.childElementCount) body.append(actionRow);
    }
    body.append(bubble);
    if (kind) {
      const meta = document.createElement('div');
      meta.className = 'message-meta';
      meta.textContent = kind;
      body.append(meta);
    }
    row.append(avatar, body);
    messages.append(row);
    scrollDown();
    return row;
  };
  const setBusy = (busy) => {
    sending = busy;
    sendButton.disabled = busy;
    sendButton.querySelector('span').textContent = busy ? '处理中' : '发送';
    if (busy) {
      const row = document.createElement('article');
      row.className = 'message assistant';
      row.id = 'typing';
      row.innerHTML = '<div class="avatar">✦</div><div class="bubble typing"><i></i><i></i><i></i></div>';
      messages.append(row);
      scrollDown();
    } else document.querySelector('#typing')?.remove();
  };
  const sendToAgent = async (text, files = []) => {
    if (sending) {
      sayToast('当前消息还在处理中，请等它完成后再选');
      return;
    }
    try { await ensureSession(); }
    catch (_) { sayToast('本地会话还没建立成功，消息仍保留，请稍后重试'); return; }
    addMessage('user', text || '请看一下这些图片', files.map(file => ({
      dataUrl: URL.createObjectURL(file), name: file.name
    })));
    const data = new FormData();
    data.append('text', text);
    files.forEach(file => data.append('images', file, file.name));
    setBusy(true);
    try {
      const response = await fetch('/api/local-chat/messages', {
        method: 'POST', headers: authHeaders(), body: data, credentials: 'same-origin'
      });
      const result = await response.json();
      if (!response.ok) throw new Error(result.message || '发送失败');
      addMessage('assistant', result.text, (result.attachments || []).map(item => ({
        dataUrl: item.dataUrl, name: item.name, selectionRank: item.selectionRank,
        selectionAction: item.selectionAction
      })), result.kind);
    } catch (error) {
      addMessage('assistant', error.message || '请求失败，请稍后重试。');
      sayToast(error.message || '请求失败');
    } finally { setBusy(false); }
  };
  const renderPreviews = () => {
    preview.replaceChildren();
    preview.hidden = chosen.length === 0;
    chosen.forEach((file, index) => {
      const item = document.createElement('div');
      item.className = 'preview-item';
      const img = document.createElement('img');
      img.src = URL.createObjectURL(file);
      img.onload = () => URL.revokeObjectURL(img.src);
      const remove = document.createElement('button');
      remove.type = 'button';
      remove.textContent = '×';
      remove.setAttribute('aria-label', '移除图片');
      remove.onclick = () => { chosen.splice(index, 1); renderPreviews(); };
      item.append(img, remove);
      preview.append(item);
    });
  };
  const hasFiles = (event) => [...(event.dataTransfer?.types || [])].includes('Files');
  const isSupportedImage = (file) => {
    const supportedTypes = ['image/jpeg', 'image/png', 'image/webp'];
    const supportedExtensions = /\.(jpe?g|png|webp)$/i;
    return supportedTypes.includes(file.type) || supportedExtensions.test(file.name);
  };
  const addImages = (files) => {
    let totalBytes = chosen.reduce((sum, file) => sum + file.size, 0);
    let added = 0;
    const rejected = { type: 0, imageSize: 0, totalSize: 0, count: 0 };
    for (const file of files) {
      if (!isSupportedImage(file)) { rejected.type++; continue; }
      if (file.size > MAX_IMAGE_BYTES) { rejected.imageSize++; continue; }
      if (chosen.length >= MAX_IMAGES) { rejected.count++; continue; }
      if (totalBytes + file.size > MAX_TOTAL_BYTES) { rejected.totalSize++; continue; }
      chosen.push(file);
      totalBytes += file.size;
      added++;
    }
    if (added) renderPreviews();
    const reasons = [];
    if (rejected.type) reasons.push(`${rejected.type} 个不是支持的图片`);
    if (rejected.imageSize) reasons.push(`${rejected.imageSize} 个超过单张 5 MiB`);
    if (rejected.totalSize) reasons.push('图片总量超过 10 MiB');
    if (rejected.count) reasons.push('图片数量超过 12 张');
    if (reasons.length) sayToast(`${added ? `已添加 ${added} 张；` : ''}未添加：${reasons.join('、')}`);
  };
  const clearDragState = () => {
    dragDepth = 0;
    chatPanel.classList.remove('drag-active');
    dropOverlay.hidden = true;
    dropOverlay.setAttribute('aria-hidden', 'true');
  };
  const start = async () => {
    document.querySelector('#localAddress').textContent = location.host;
    const response = await fetch('/api/local-chat/session', { credentials: 'same-origin' });
    if (!response.ok) throw new Error('无法建立本地会话');
    csrf = (await response.json()).csrfToken;
    window.setInterval(pollEvents, 1600);
  };
  const ensureSession = async () => {
    if (csrf) return;
    if (!sessionInitialization) {
      sessionInitialization = start().catch((failure) => {
        sessionInitialization = null;
        throw failure;
      });
    }
    await sessionInitialization;
  };
  const authHeaders = () => ({ 'X-Local-Chat-CSRF': csrf });
  const selectCandidate = async (action, rank) => {
    if (sending) {
      sayToast('当前消息还在处理中，请等它完成后再选');
      return;
    }
    try { await ensureSession(); }
    catch (_) { sayToast('本地会话还没建立成功，请稍后重试'); return; }
    addMessage('user', `选择第${rank}件候选`);
    setBusy(true);
    try {
      const response = await fetch('/api/local-chat/actions/select', {
        method: 'POST',
        headers: { ...authHeaders(), 'Content-Type': 'application/json' },
        credentials: 'same-origin',
        body: JSON.stringify({ action })
      });
      const result = await response.json();
      if (!response.ok) throw new Error(result.message || '这组候选已失效，请重新获取候选');
      addMessage('assistant', result.message || '已选中这件候选。', [], '', result.nextActions || []);
    } catch (error) {
      addMessage('assistant', error.message || '选款暂时没有完成，请重新选择。');
      sayToast(error.message || '选款暂时没有完成');
    } finally { setBusy(false); }
  };
  const runWorkflowAction = async (actionId, label) => {
    if (sending) return;
    try { await ensureSession(); }
    catch (_) { sayToast('本地会话还没建立成功，请稍后重试'); return; }
    addMessage('user', label);
    setBusy(true);
    try {
      const response = await fetch('/api/local-chat/actions/workflow', {
        method: 'POST',
        headers: { ...authHeaders(), 'Content-Type': 'application/json' },
        credentials: 'same-origin',
        body: JSON.stringify({ actionId })
      });
      const result = await response.json();
      if (!response.ok) throw new Error(result.message || '这个步骤暂时没有完成');
      const reply = result.reply;
      if (reply) {
        addMessage('assistant', reply.text, (reply.attachments || []).map(item => ({
          dataUrl: item.dataUrl, name: item.name, selectionRank: item.selectionRank,
          selectionAction: item.selectionAction
        })), reply.kind);
      } else addMessage('assistant', result.message || '已完成当前步骤。');
    } catch (error) {
      addMessage('assistant', error.message || '当前步骤暂时没有完成，可以稍后重试。');
      sayToast(error.message || '当前步骤暂时没有完成');
    } finally { setBusy(false); }
  };
  async function pollEvents() {
    if (!csrf) return;
    try {
      const response = await fetch(`/api/local-chat/events?after=${eventCursor}`, {
        headers: authHeaders(), credentials: 'same-origin', cache: 'no-store'
      });
      if (!response.ok) return;
      const batch = await response.json();
      for (const event of batch) {
        eventCursor = Math.max(eventCursor, event.id);
        if (event.kind === 'IMAGE' && event.imageUrl) {
          const imageResponse = await fetch(event.imageUrl, { headers: authHeaders(), credentials: 'same-origin' });
          if (imageResponse.ok) {
            const blob = await imageResponse.blob();
            addMessage('assistant', event.text, [{ url: URL.createObjectURL(blob), alt: event.text }], '后台任务 · ' + event.taskId);
          }
        } else addMessage('assistant', event.text, [], '后台任务 · ' + event.taskId);
      }
    } catch (_) { /* A later poll will reconnect without interrupting the conversation. */ }
  }
  document.querySelector('#attachButton').onclick = () => input.click();
  selectionToggle.addEventListener('click', () => {
    clickToSelect = !clickToSelect;
    localStorage.setItem('ykd.local-chat.click-to-select', String(clickToSelect));
    renderSelectionToggle();
  });
  renderSelectionToggle();
  messages.addEventListener('click', (event) => {
    const actionButton = event.target.closest('.workflow-action[data-action-id]');
    if (actionButton) {
      void runWorkflowAction(actionButton.dataset.actionId, actionButton.textContent);
      return;
    }
    const card = event.target.closest('.candidate-card[data-selection-rank][data-selection-action]');
    if (!card) return;
    if (!clickToSelect) {
      sayToast('点选衣服已关闭，可在对话标题处重新开启');
      return;
    }
    const rank = Number(card.dataset.selectionRank);
    if (!Number.isInteger(rank) || rank < 1) return;
    try {
      void selectCandidate(JSON.parse(card.dataset.selectionAction), rank);
    } catch (_) {
      sayToast('这张候选卡片的信息无效，请重新获取候选');
    }
  });
  input.addEventListener('change', () => {
    addImages([...input.files]);
    input.value = '';
  });
  chatPanel.addEventListener('dragenter', (event) => {
    if (!hasFiles(event)) return;
    event.preventDefault();
    dragDepth++;
    chatPanel.classList.add('drag-active');
    dropOverlay.hidden = false;
    dropOverlay.setAttribute('aria-hidden', 'false');
  });
  chatPanel.addEventListener('dragover', (event) => {
    if (!hasFiles(event)) return;
    event.preventDefault();
    event.dataTransfer.dropEffect = 'copy';
  });
  chatPanel.addEventListener('dragleave', (event) => {
    if (!hasFiles(event)) return;
    event.preventDefault();
    dragDepth = Math.max(0, dragDepth - 1);
    if (!dragDepth) clearDragState();
  });
  chatPanel.addEventListener('drop', (event) => {
    if (!hasFiles(event)) return;
    event.preventDefault();
    clearDragState();
    addImages([...event.dataTransfer.files]);
  });
  document.addEventListener('dragover', (event) => {
    if (hasFiles(event)) event.preventDefault();
  }, true);
  document.addEventListener('drop', (event) => {
    if (hasFiles(event) && !chatPanel.contains(event.target)) {
      event.preventDefault();
      sayToast('把图片拖到对话区域即可添加');
    }
  }, true);
  document.querySelectorAll('[data-prompt]').forEach((button) => {
    button.addEventListener('click', () => {
      const text = button.dataset.prompt || '';
      if (button.dataset.send === 'true') void sendToAgent(text);
      else { prompt.value = text; prompt.focus(); }
    });
  });
  const SpeechRecognition = window.SpeechRecognition || window.webkitSpeechRecognition;
  if (!SpeechRecognition) {
    voiceButton.addEventListener('click', () => sayToast('此浏览器没有在线语音识别，请使用 Chrome 或 Edge。'));
  } else {
    let recognition = null;
    let listening = false;
    voiceButton.addEventListener('click', () => {
      if (listening) {
        recognition?.stop();
        return;
      }
      if (sending) {
        sayToast('当前请求处理中，完成后再开始语音输入');
        return;
      }
      recognition = new SpeechRecognition();
      recognition.lang = 'zh-CN';
      recognition.continuous = false;
      recognition.interimResults = false;
      recognition.onresult = (event) => {
        const transcript = [...event.results].map(result => result[0]?.transcript || '').join('').trim();
        if (!transcript) return;
        prompt.value = [prompt.value.trim(), transcript].filter(Boolean).join('，');
        prompt.dispatchEvent(new Event('input'));
        prompt.focus();
        sayToast('语音已转成文字，可检查后发送');
      };
      recognition.onerror = (event) => {
        if (event.error !== 'aborted' && event.error !== 'no-speech') sayToast('语音识别没有完成，请再试一次');
      };
      recognition.onend = () => {
        listening = false;
        voiceButton.classList.remove('recording');
        voiceButton.setAttribute('aria-pressed', 'false');
        voiceButton.title = '点击开始语音输入';
      };
      try {
        recognition.start();
        listening = true;
        voiceButton.classList.add('recording');
        voiceButton.setAttribute('aria-pressed', 'true');
        voiceButton.title = '正在听取，点击结束';
        sayToast('正在听取中文语音…');
      } catch (_) {
        listening = false;
        sayToast('语音输入暂时无法启动，请检查麦克风权限');
      }
    });
  }
  prompt.addEventListener('input', () => {
    prompt.style.height = 'auto';
    prompt.style.height = Math.min(130, prompt.scrollHeight) + 'px';
  });
  prompt.addEventListener('keydown', (event) => {
    if (event.key === 'Enter' && !event.shiftKey) { event.preventDefault(); form.requestSubmit(); }
  });
  form.addEventListener('submit', async (event) => {
    event.preventDefault();
    if (sending) return;
    const text = prompt.value.trim();
    if (!text && !chosen.length) return;
    try { await ensureSession(); }
    catch (_) { sayToast('本地会话还没建立成功，输入和图片仍保留，请稍后重试'); return; }
    const files = [...chosen];
    prompt.value = '';
    prompt.style.height = '39px';
    chosen = [];
    renderPreviews();
    await sendToAgent(text, files);
  });
  document.querySelector('#clearButton').addEventListener('click', async () => {
    if (sending) return;
    try {
      await ensureSession();
      const response = await fetch('/api/local-chat/conversation', {
        method: 'POST', headers: authHeaders(), credentials: 'same-origin'
      });
      const result = await response.json();
      if (!response.ok) throw new Error(result.message || '清空失败');
      messages.replaceChildren(welcome);
      welcome.hidden = false;
      sayToast(result.message || '已开始新对话');
    } catch (error) { sayToast(error.message || '清空失败'); }
  });
  ensureSession().catch(() => sayToast('本地会话暂时无法建立，稍后可以重试'));
})();
