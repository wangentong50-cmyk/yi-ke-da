import { readFileSync } from 'node:fs';
import vm from 'node:vm';
import test from 'node:test';
import assert from 'node:assert/strict';

const source = readFileSync(new URL('../src/main/resources/static/storefront/storefront-camera.js', import.meta.url), 'utf8');
function harness(getUserMedia) {
  const nodes = new Map(), timers = new Map(), listeners = new Map();
  let nextTimer = 0;
  const document = { hidden: false, addEventListener: (name, callback) => listeners.set(name, callback),
    getElementById(id) {
      if (!nodes.has(id)) nodes.set(id, { hidden: false, disabled: false, textContent: '', open: false,
        videoWidth: 720, videoHeight: 1280, srcObject: null, addEventListener(name, cb) { this[name] = cb; },
        showModal() { this.open = true; }, close() { this.open = false; this.closeEvent?.(); },
        removeAttribute(name) { delete this[name]; }, play: async () => {} });
      const node = nodes.get(id);
      node.addEventListener = (name, cb) => { if (name === 'close') node.closeEvent = cb; };
      return node;
    },
    createElement: () => ({ getContext: () => ({ drawImage() {} }),
      toBlob(callback) { callback(new Blob(['jpeg-probe'], { type: 'image/jpeg' })); } }) };
  const window = { addEventListener(name, callback) { listeners.set(name, callback); } };
  const context = vm.createContext({ document, window, navigator: { mediaDevices: { getUserMedia } },
    Blob, File, URL: { createObjectURL: () => 'blob:probe', revokeObjectURL() {} },
    setTimeout(callback) { const id = ++nextTimer; timers.set(id, callback); return id; },
    clearTimeout(id) { timers.delete(id); } });
  vm.runInContext(source, context);
  return { camera: window.StorefrontCamera, node: id => document.getElementById(id), document, listeners,
    tick() { const item = timers.entries().next().value; if (item) { timers.delete(item[0]); item[1](); } }, timers };
}
const flush = () => new Promise(resolve => setImmediate(resolve));
test('cancelling a retake clears its upload intent, while upload fallback retains it', async () => {
  let cancelled=0, uploads=0;
  const h=harness(async()=>{throw new Error('offline');});
  h.camera.open({onCancel(){cancelled++;},onUpload(){uploads++;}});await flush();
  h.node('cameraUploadButton').onclick();assert.equal(uploads,1);assert.equal(cancelled,0);
  h.camera.open({onCancel(){cancelled++;}});await flush();h.node('closeCamera').onclick();
  assert.equal(cancelled,1);h.camera.close();assert.equal(cancelled,1);
});
function trackStream() { let stops = 0; return { stream: { getTracks: () => [{ stop() { stops++; } }] }, stops: () => stops }; }

test('permission denial keeps a usable upload fallback and does not fabricate a capture', async () => {
  let uploads = 0, captures = 0;
  const h = harness(async () => { throw Object.assign(new Error('denied'), { name: 'NotAllowedError' }); });
  h.camera.open({ onUse() { captures++; }, onUpload() { uploads++; } }); await flush();
  assert.match(h.node('cameraStatus').textContent, /权限/);
  assert.equal(h.node('takePhotoButton').disabled, true);
  h.node('cameraUploadButton').onclick();
  assert.equal(uploads, 1); assert.equal(captures, 0); assert.equal(h.node('cameraDialog').open, false);
});
test('a permission response arriving after closure immediately releases its stream', async () => {
  let resolve;
  const track = trackStream(), h = harness(() => new Promise(r => { resolve = r; }));
  h.camera.open({}); h.camera.close(); resolve(track.stream); await flush();
  assert.equal(track.stops(), 1); assert.equal(h.node('cameraVideo').srcObject, null);
});
test('capture requires countdown and explicit confirmation, stops preview, and returns an image input', async () => {
  const track = trackStream(), captures = [], h = harness(async () => track.stream);
  h.camera.open({ onUse: file => captures.push(file) }); await flush();
  h.node('takePhotoButton').onclick(); assert.equal(captures.length, 0);
  h.tick(); h.tick(); h.tick();
  assert.equal(track.stops(), 1); assert.equal(captures.length, 0);
  assert.equal(h.node('cameraPreview').hidden, false);
  await h.node('useCameraPhotoButton').onclick();
  assert.equal(captures.length, 1); assert.equal(captures[0].type, 'image/jpeg');
  assert.equal(h.node('cameraDialog').open, false); assert.equal(h.node('cameraVideo').srcObject, null);
});
test('leaving the visible page cancels countdown and releases the live camera', async () => {
  const track = trackStream(), h = harness(async () => track.stream);
  h.camera.open({}); await flush(); h.node('takePhotoButton').onclick();
  h.document.hidden = true; h.listeners.get('visibilitychange')();
  assert.equal(track.stops(), 1); assert.equal(h.timers.size, 0); assert.equal(h.node('cameraDialog').open, false);
});
test('retaking creates a fresh stream and neither captured image is sent before confirmation', async () => {
  const first = trackStream(), second = trackStream(); let calls = 0, captures = 0;
  const h = harness(async () => ++calls === 1 ? first.stream : second.stream);
  h.camera.open({ onUse() { captures++; } }); await flush();
  h.node('takePhotoButton').onclick(); h.tick(); h.tick(); h.tick();
  await h.node('retakeCameraButton').onclick(); await flush();
  assert.equal(first.stops(), 1); assert.equal(h.node('cameraPreview').hidden, true); assert.equal(captures, 0);
  h.camera.close(); assert.equal(second.stops(), 1);
});
