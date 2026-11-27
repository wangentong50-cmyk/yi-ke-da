(function (root) {
  'use strict';
  // Historical buttons may predate the photo becoming ready. Resolve against current session state.
  function actions(actions, photo) {
    if (!photo?.readyForTryOn) return actions;
    const hasTryOn = actions.some(a => a.id === 'TRY_ON');
    return actions.flatMap(a => a.id !== 'TRY_ON_PHOTO' ? [a]
      : hasTryOn ? [] : [{ ...a, id: 'TRY_ON', label: '试穿这套' }]);
  }
  function resolveAction(id, photo) {
    return id === 'TRY_ON_PHOTO' && photo?.readyForTryOn ? 'TRY_ON' : id;
  }
  const api = { actions, resolveAction };
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  else root.StorefrontPhoto = api;
})(typeof globalThis !== 'undefined' ? globalThis : this);
