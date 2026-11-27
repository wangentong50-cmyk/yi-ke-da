/* A camera is an image input. It never decides intent or starts a try-on task. */
(() => {
  const $ = id => document.getElementById(id);
  let stream = null, generation = 0, countdownTimer = null, file = null, previewUrl = '', callbacks = null;
  function release() {
    generation++;
    clearTimeout(countdownTimer); countdownTimer = null;
    if (stream) stream.getTracks().forEach(track => track.stop());
    stream = null; $('cameraVideo').srcObject = null;
    if (previewUrl) URL.revokeObjectURL(previewUrl);
    previewUrl = ''; file = null; $('cameraPreview').removeAttribute('src');
    $('cameraCountdown').hidden = true;
  }
  function close(cancelled = true) {
    const cancel = callbacks?.onCancel; callbacks = null;
    release(); if ($('cameraDialog').open) $('cameraDialog').close();
    if (cancelled && cancel) cancel();
  }
  async function start() {
    release();
    const turn = generation;
    $('cameraVideo').hidden = false; $('cameraPreview').hidden = true;
    $('useCameraPhotoButton').hidden = true; $('retakeCameraButton').hidden = true;
    $('takePhotoButton').hidden = false; $('takePhotoButton').disabled = true;
    $('cameraStatus').textContent = '正在打开摄像头…';
    if (!navigator.mediaDevices?.getUserMedia) {
      $('cameraStatus').textContent = '当前浏览器无法打开摄像头，可以使用下面的“改用已有照片”。'; return;
    }
    try {
      const opened = await navigator.mediaDevices.getUserMedia({ audio: false,
        video: { width: { ideal: 1280 }, height: { ideal: 1920 } } });
      if (turn !== generation || !$('cameraDialog').open) { opened.getTracks().forEach(track => track.stop()); return; }
      stream = opened; $('cameraVideo').srcObject = opened;
      await $('cameraVideo').play();
      if (turn !== generation) return;
      $('cameraStatus').textContent = '让头顶、正脸和双脚完整入镜，准备好后点击拍照。';
      $('takePhotoButton').disabled = !$('cameraVideo').videoWidth;
    } catch (error) {
      if (turn !== generation) return;
      if (stream) stream.getTracks().forEach(track => track.stop());
      stream = null; $('cameraVideo').srcObject = null;
      $('cameraStatus').textContent = error.name === 'NotAllowedError' ? '摄像头权限未开启。可以在浏览器允许摄像头，或改用已有照片。'
        : error.name === 'NotFoundError' ? '没有找到摄像头，可以连接摄像头，或改用已有照片。'
        : '摄像头暂时无法使用，请关闭占用它的程序，或改用已有照片。';
    }
  }
  $('cameraVideo').onloadeddata = () => { if (stream && $('cameraDialog').open && !file) $('takePhotoButton').disabled = false; };
  $('takePhotoButton').onclick = () => {
    if (!stream || !$('cameraVideo').videoWidth || countdownTimer) return;
    const turn = generation;
    let seconds = 3;
    $('takePhotoButton').disabled = true; $('cameraCountdown').hidden = false;
    function tick() {
      if (turn !== generation) return;
      if (seconds > 0) { $('cameraCountdown').textContent = seconds--; countdownTimer = setTimeout(tick, 1000); return; }
      countdownTimer = null; $('cameraCountdown').hidden = true;
      const video = $('cameraVideo'), canvas = document.createElement('canvas');
      const scale = Math.min(1, 1600 / Math.max(video.videoWidth, video.videoHeight));
      canvas.width = Math.round(video.videoWidth * scale); canvas.height = Math.round(video.videoHeight * scale);
      const context = canvas.getContext('2d');
      if (!context || !canvas.width || !canvas.height) { $('cameraStatus').textContent = '画面尚未准备好，请重新打开摄像头。'; return; }
      context.drawImage(video, 0, 0, canvas.width, canvas.height);
      canvas.toBlob(blob => {
        if (turn !== generation || !blob) return;
        file = new File([blob], '现场全身照.jpg', { type: 'image/jpeg' });
        previewUrl = URL.createObjectURL(blob); $('cameraPreview').src = previewUrl;
        $('cameraVideo').hidden = true; $('cameraPreview').hidden = false; $('takePhotoButton').hidden = true;
        $('useCameraPhotoButton').hidden = false; $('retakeCameraButton').hidden = false;
        $('cameraStatus').textContent = '确认是否看清全身。使用这张照片后，我会继续你的搭配任务。';
        if (stream) stream.getTracks().forEach(track => track.stop());
        stream = null; video.srcObject = null;
      }, 'image/jpeg', .9);
    }
    tick();
  };
  $('useCameraPhotoButton').onclick = async () => {
    if (!file) return;
    const chosen = file, use = callbacks?.onUse; close(false);
    if (use) await use(chosen);
  };
  $('retakeCameraButton').onclick = start;
  $('closeCamera').onclick = () => close();
  $('cameraDialog').addEventListener('close', () => { if (!$('cameraDialog').open) { if (callbacks) close(); else release(); } });
  $('cameraUploadButton').onclick = () => { const upload = callbacks?.onUpload; close(false); if (upload) upload(); };
  document.addEventListener('visibilitychange', () => { if (document.hidden) close(); });
  window.addEventListener('pagehide', close);
  window.StorefrontCamera = { close, open(options) { close(); callbacks = options;
    $('cameraDialog').showModal(); void start(); } };
})();
