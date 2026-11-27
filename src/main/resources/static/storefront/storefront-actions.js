(function (root) {
  'use strict';
  // Presentation of verified action IDs only. Natural language still goes to the LLM.
  function present(actions, hasCandidateGallery = false) {
    const unique = [...new Map(actions.filter(a => a.id && a.label).map(a => [a.id, a])).values()];
    const board = unique.some(a => a.id === 'TRY_ON') && unique.some(a => a.id === 'DISLIKE')
      || unique.some(a => a.id === 'TRY_ON_PHOTO') && unique.some(a => a.id === 'DISLIKE');
    const single = unique.find(a => a.id === 'TRY_ON_SINGLE')?.label || '';
    const slot = single.includes('裤子') ? '裤子' : single.includes('下装') ? '下装'
      : single.includes('上衣') || single.includes('上装') ? '上衣' : single.includes('外套') ? '外套' : '';
    const defaults = { BACK_TO_CANDIDATES: slot ? `换${slot === '裤子' ? '条' : '件'}${slot}` : '回到选款',
      MORE_OPTIONS: slot ? `再推荐一批${slot}` : '推荐新一批', PREVIOUS_BATCH: '回看上一批', NEXT_BATCH: '回看下一批',
      CANCEL_TRY_ON: '暂不试穿，继续选', DISLIKE: '搭配不合适', REPLACE_TRY_ON_PHOTO: '换张照片',
      TRY_ON_PHOTO: unique.some(a => a.id === 'TRY_ON') ? '换张照片' : '拍照试穿这套' };
    const ids = board ? [unique.some(a => a.id === 'TRY_ON') ? 'TRY_ON' : 'TRY_ON_PHOTO', 'BACK_TO_CANDIDATES', 'DISLIKE']
      : ['MAKE_BOARD', 'TRY_ON_SINGLE', 'FIND_COMPANION', 'MORE_OPTIONS', 'BACK_TO_CANDIDATES'];
    const primaryId = ids.find(id => unique.some(a => a.id === id)) || unique[0]?.id;
    const sorted = [...unique].sort((a, b) => {
      const rank = x => ids.includes(x.id) ? ids.indexOf(x.id) : ids.length;
      return rank(a) - rank(b);
    });
    const visible = [], more = [];
    for (const action of sorted) {
      if (hasCandidateGallery && ['MORE_OPTIONS', 'PREVIOUS_BATCH', 'NEXT_BATCH'].includes(action.id)) continue;
      // Already contextual backend labels (including photo anchors without a single-trial action) win.
      let label = board && defaults[action.id] ? defaults[action.id] : action.label;
      if (board && ['BACK_TO_CANDIDATES','MORE_OPTIONS'].includes(action.id)
          && /^(换件|换条|再推荐一批)/.test(action.label)) label=action.label;
      if (board && action.id === 'TRY_ON_SINGLE') label = slot ? `只试${slot === '裤子' ? '这条' : '这件'}${slot}` : '只试刚选的这件';
      const item = { ...action, label, primary: action.id === primaryId };
      if (visible.length < (hasCandidateGallery ? 2 : 3) && (!board || ids.includes(action.id))) visible.push(item); else more.push(item);
    }
    return { visible, more };
  }
  const api = { present };
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  else root.StorefrontActions = api;
})(typeof globalThis !== 'undefined' ? globalThis : this);
