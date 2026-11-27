"""Build a local review document only. No model calls, database access or evaluation execution."""
import hashlib,json,pathlib
from PIL import Image
ROOT=pathlib.Path(__file__).resolve().parents[1]
OUT=ROOT/'docs/evaluation/storefront-cases-20261031'
def digest(p):return hashlib.sha256(p.read_bytes()).hexdigest()
case_path=OUT/'cases.json';photo_path=OUT/'photo-provenance.json';cases=json.loads(case_path.read_text(encoding='utf-8'));photos=json.loads(photo_path.read_text(encoding='utf-8'))
for p in photos['photos']:
 file=OUT/p['file'];p['sha256']=digest(file)
 with Image.open(file) as im:p['width'],p['height']=im.size
photo_path.write_text(json.dumps(photos,ensure_ascii=False,indent=2),encoding='utf-8')
case_hash=digest(case_path);photo_hash=digest(photo_path)
data={'reportId':'20261031-'+hashlib.sha256((case_hash+photo_hash).encode()).hexdigest()[:12],
 'caseSetSha256':case_hash,'photoManifestSha256':photo_hash,'cases':cases['cases'],'photos':photos['photos'],
 'firstWave':json.loads((OUT/'first-wave.json').read_text(encoding='utf-8'))['caseIds']}
encoded=json.dumps(data,ensure_ascii=False).replace('<','\\u003c').replace('>','\\u003e').replace('&','\\u0026')
html='''<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>门店评测 · 用例与照片审核</title><link rel="stylesheet" href="review-report.css"></head><body>
<header><span class="eyebrow">STOREFRONT EVALUATION · REVIEW</span><h1>先确认标准，再开始评测</h1><span class="badge">待你审核 · 尚未执行</span><p class="lead">照片由我准备，你只需看图确认、勾选认可的用例。有疑问可写意见或暂不纳入。保存审核文件后交回聊天，再据此准备并执行评测。</p><div class="stats"><span><strong>2</strong>张合成样图</span><span><strong>77</strong>个用例</span><span><strong>12</strong>类流程</span><span><strong>0</strong>次新评测</span></div></header>
<div class="layout"><aside><a href="#photoSection">01 照片与标签</a><a href="#caseSection">02 用例与标准</a><div id="familyNav"></div><a href="#confirmation">03 保存审核</a><p class="note">只覆盖当前门店网页。<br>微信、提醒不纳入。<br>所有同意项默认不勾选。</p></aside><main>
<section class="panel" id="photoSection"><div class="step">01 / 看图确认</div><h2>这两张照片是否适合作为测试样本？</h2><p class="muted small">均由内置imagegen生成，未使用客户照片或第三方参考图。下面的标签是待审核建议，可直接修改。合成图主要用于验证流程，不能代表所有真实光照、遮挡和真人拍摄场景。</p><div id="photos" class="photos"></div></section>
<section class="panel" id="caseSection"><div class="step">02 / 勾选范围</div><h2>确认你认可的目标和通过标准</h2><p class="muted small">可以逐条勾选，也可以查看后认可一整组。备注用于修改标准，不会自动变成新答案。商品库存、颜色和照片真值还需独立准备；勾选不会立即调用模型或提交试穿。</p><div class="toolbar"><label class="check"><input type="checkbox" id="firstWaveOnly"><span>只看首批优先的29条（仅筛选，不自动认可）</span></label></div><div id="caseGroups"></div></section>
<section class="panel" id="confirmation"><div class="step">03 / 保存审核</div><h2>把确认的范围交回来</h2><ol class="help-list"><li>确认照片标签，并勾选认可的用例。</li><li>有不同意见就在对应位置填写；也可暂不纳入。</li><li>导出审核JSON，回到聊天附上文件或告诉我保存位置。</li></ol><div class="field"><label for="overallNote">整体意见（可留空）</label><textarea id="overallNote" rows="3" placeholder="例如：这次先测检索和引用，审美质量稍后再测。"></textarea></div><label class="check review-confirmation"><input type="checkbox" id="confirmReview"><span>我已查看勾选项，认可这些目标和通过标准，同意将所选范围用于后续评测准备。</span></label><div class="notice">本页只记录审核。未审核不代表同意；没有准备好金标、数据或执行适配器的用例仍会标为待准备，不会冒充已执行或已通过。报告不连接门店业务接口。</div><label class="field">恢复以前导出的审核文件<input type="file" id="importReview" accept="application/json,.json"></label><p id="importStatus" class="save-status" role="status"></p></section>
</main></div><footer class="footer"><div class="footer-inner"><div class="footer-count"><strong id="reviewCounts">正在读取清单…</strong><div id="saveStatus" class="save-status" role="status"></div></div><div class="buttons"><button type="button" class="button" id="exportDraft">保存审核草稿</button><button type="button" class="button primary" id="exportConfirmed" disabled>导出已确认审核</button></div></div></footer>
<dialog id="photoDialog" class="image-dialog"><div class="dialog-heading"><strong id="photoDialogTitle"></strong><button id="closePhotoDialog" type="button" aria-label="关闭照片大图">关闭</button></div><img id="photoDialogImage" alt="测试样本大图"></dialog>
<script id="reviewData" type="application/json">__DATA__</script><script src="review-report.js"></script></body></html>'''.replace('__DATA__',encoded)
(OUT/'approval.html').write_text(html,encoding='utf-8')
manifest={'reportId':data['reportId'],'caseSetSha256':case_hash,'photoManifestSha256':photo_hash,'reportSha256':digest(OUT/'approval.html'),'uiAssets':{name:digest(OUT/name) for name in ['review-report.js','review-report.css']},'caseCount':len(data['cases']),'photos':[{k:p[k] for k in ['id','file','sha256','width','height']} for p in data['photos']],
 'status':'AWAITING_USER_REVIEW','defaultApprovalCount':0,'evaluationStarted':False,'source':'BUILT_IN_IMAGE_GEN','promptSet':'photo-provenance.json'}
(OUT/'review-report-manifest.json').write_text(json.dumps(manifest,ensure_ascii=False,indent=2),encoding='utf-8')
print(json.dumps({'reportId':data['reportId'],'cases':len(data['cases']),'photos':len(data['photos']),'file':str(OUT/'approval.html'),'newEvaluations':0},ensure_ascii=False))
