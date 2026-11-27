(function (root) {
  'use strict';
  // Only real interaction or verified in-flight work renews a session. Polling does not.
  function create(options) {
    const now = options.now || Date.now;
    let view = null, deadline = 0, dirty = false, lastRenewal = -Infinity, inFlight = null, generation = 0;
    const same = token => view && generation === token;
    const expiry = value => Date.parse(value?.journeyExpiresAt);
    function update(value) {
      if (value?.authenticated && value.journeyId === view?.journeyId && Number.isFinite(expiry(value))) {
        view = value; deadline = expiry(value);
        options.onUpdate?.(value);
      }
    }
    async function confirm() {
      const token = generation;
      try {
        const actual = await options.read();
        if (!same(token)) return;
        // Missing time metadata is a contract error, not proof that the server ended the experience.
        if (actual?.authenticated && actual.journeyId === view.journeyId && !Number.isFinite(expiry(actual))) return;
        if (actual?.authenticated && actual.journeyId === view.journeyId && expiry(actual) > now()) update(actual);
        else {
          const reason = actual?.authenticated && actual.journeyId !== view.journeyId ? 'REPLACED' : 'IDLE';
          stop(); options.onExpire?.(reason);
        }
      } catch (_) { /* A transient outage is not evidence of logout. Retry on the next tick. */ }
    }
    async function renew(processing = false, force = false) {
      if (!view) return;
      if (inFlight) return inFlight;
      if (!force && now() - lastRenewal < 30000) return;
      const token = generation, current = view, wasDirty = dirty;
      dirty = false; lastRenewal = now();
      const request = options.renew(current.journeyId, processing);
      inFlight = Promise.resolve(request).then(value => { if (same(token)) update(value); })
        .catch(async error => {
          if (!same(token)) return;
          dirty = dirty || wasDirty;
          if (error.status === 401 || error.status === 403 || error.code === 'JOURNEY_NOT_OWNED') await confirm();
          throw error;
        }).finally(() => { if (same(token)) inFlight = null; });
      return inFlight;
    }
    function start(value) {
      stop(); view = value; deadline = expiry(value); dirty = false; lastRenewal = -Infinity;
    }
    function stop() { generation++; view = null; dirty = false; inFlight = null; options.onWarning?.(0); }
    function presence() { if (view) dirty = true; }
    async function touch() {
      presence();
      if (inFlight) await inFlight;
      if (view && dirty) return renew(false, true);
    }
    async function tick() {
      if (!view) return;
      try {
        if (dirty) await renew(false);
        else if (options.processing?.()) await renew(true);
      } catch (_) { return; }
      if (!view) return;
      const remaining = deadline - now();
      if (!Number.isFinite(remaining) || remaining <= 0) return confirm();
      options.onWarning?.(remaining <= 60000 && !options.processing?.() ? Math.ceil(remaining / 1000) : 0);
    }
    return { start, stop, presence, touch, tick, confirm };
  }
  const api = { create };
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.StorefrontSessionActivity = api;
})(typeof globalThis === 'object' ? globalThis : this);
