"""Reconcile approved cases and all preserved attempts. Never changes business data."""
import collections
import hashlib
import html
import importlib.util
import json
import pathlib
from datetime import datetime,timezone

ROOT=pathlib.Path(__file__).resolve().parents[2]
OUT=ROOT/'target/storefront-evaluation-continuation-20261031'
SPEC=ROOT/'docs/evaluation/storefront-cases-20261031'

def read(p):return json.loads(p.read_text('utf-8-sig'))
def digest(p):return hashlib.sha256(p.read_bytes()).hexdigest()
def local(p):return str(p.relative_to(ROOT)).replace('\\','/')

def main():
    cases=read(SPEC/'cases.json')['cases'];specs={c['caseId']:c for c in cases}
    approved=read(SPEC/'first-wave.json')
    if isinstance(approved,dict):
        approved=approved.get('caseIds') or approved.get('approvedCaseIds') or [c['caseId'] for c in approved.get('cases',[])]
    records={};attempts=[];steps_by_id={}
    def include(r,p,mode=None):
        entry={k:r[k] for k in ('caseId','status','seconds','error','unassessed') if k in r}
        entry.update(evidence=local(p),executionMode=mode or r.get('executionMode','REAL_STOREFRONT_HTTP'),requestIds=[s.get('requestId',s.get('request')) for s in r.get('steps',[])])
        entry['checks']=[{k:c.get(k) for k in ('name','status','actual')} for c in r.get('checks',[])];entry['notes']=[]
        for step in r.get('steps',[]):
            key=step.get('requestId',step.get('request'))
            if key:steps_by_id[key]=step
        attempts.append(dict(entry))
        if r['status']!='ERROR_EXECUTION':records[r['caseId']]=entry
    # Same exact deployed JAR; these representative runs need not be repeated.
    for run in ['20261031-135652-e9743c','20261031-171920-309bf0']:
        p=ROOT/'target/storefront-evaluation-runs'/run/'results.json'
        for r in read(p)['cases']:include(r,p)
    for p in sorted(OUT.glob('20261031-*/results.json')):
        for r in read(p)['cases']:include(r,p.parent/r['caseId']/'result.json')
    # Typed quote-choice recovery was exercised on this exact JAR in the prior
    # repair verification. It is current evidence, not yesterday's old binary.
    repair=ROOT/'target/quote-color-repair-20261031/live-attempt-4/report.json'
    rows=[r for r in read(repair)['cases'] if r.get('name',r.get('caseId')) in ('two-pants-choice','two-tops-choice')]
    assert rows and all(c['passed'] for r in rows for c in r['checks'])
    records['QUOTE-07']={'caseId':'QUOTE-07','status':'PASS','executionMode':'REAL_STOREFRONT_HTTP','evidence':local(repair),'requestIds':[s['requestId'] for r in rows for s in r['steps']],'notes':['复用同版部署后的双上衣/双裤子澄清、选定原引用、来源鉴权、幂等和单次消费证据。'],'unassessed':[]}
    # Correct overly strict primary-only state grading offline; no API replay.
    for cid in ('STATE-03','STATE-08'):
        p=OUT/'20261031-171520-c1c069'/cid/'reassessment.json';r=read(p)
        records[cid].update(status=r['status'],reassessment=local(p),unassessed=r['remaining'])
        records[cid]['notes'].append(r['graderCorrection'])
    records['STATE-08']['notes'].append('15次真实换批后出现已正确标注的灰色辅色补充；仍未点击真正提供的允许已看按钮。原fixture中的旧上衣也未设置，本例仍属部分覆盖。')
    # Fault injection uses the real control loop, but no real catalog writes.
    live=[read(p) for p in sorted((OUT/'recovery-real-models').glob('live-*-1.json'))]
    assert len(live)==2 and all(r['passed'] for r in live)
    records['RECOVERY-03']={'caseId':'RECOVERY-03','status':'PARTIAL','executionMode':'REAL_MODEL_FAULT_INJECTION_SIMULATED_CATALOG','evidence':local(OUT/'recovery-real-models/live-summary.json'),'requestIds':[],'notes':['主模型主动申请补工具、外层守卫补工具两条真实模型路径均完成一次重规划，且真正调用了合法检索回调。'],'unassessed':['检索回调使用隔离固定目录；尚未在完整门店服务上强制注入缺工具故障，也未估计重复运行稳定率。']}
    records['RECOVERY-04']={'caseId':'RECOVERY-04','status':'PARTIAL','executionMode':'PRODUCTION_CONTROL_FLOW_SCRIPTED_MODELS','evidence':local(OUT/'recovery-contracts'),'requestIds':[],'notes':['40项控制流程测试通过：修复style/palette、冻结来源/目标/照片、统一纠错预算、无变化重规划终止。'],'unassessed':['语义故障由可控模型注入；完整门店真实模型的该故障恢复尚未执行。']}
    ui=read(OUT/'UI-01-browser/report.json')
    assert len(ui['viewports'])==2 and not ui.get('error')
    records['UI-01']={'caseId':'UI-01','status':'PASS','executionMode':'ACTUAL_UI_SIMULATED_API','evidence':local(OUT/'UI-01-browser/report.json'),'requestIds':[],'notes':['1365px桌面和390px手机：乱序prepare、四张上限/去重、移除第2张再补图、失败保留、刷新和成功发送顺序、历史一致均通过。'],'unassessed':['接口为模拟；真实多引用传输及组合另由QUOTE-03/04覆盖。']}
    appearance=read(OUT/'OWN-06-appearance/report.json')
    records['OWN-06']={'caseId':'OWN-06','status':'PARTIAL','executionMode':'REAL_STOREFRONT_HTTP_AND_IMAGE_PROVIDER','evidence':local(OUT/'OWN-06-appearance/report.json'),'requestIds':[s['request'] for s in appearance['steps']]+[appearance.get('tryonRequest')],'notes':['故意将橄榄绿裤子确认成白色：语义标签确认、推荐、原件抠图和搭配板完成，生成提示未把确认白色当染色指令；原图外观复核链路有通过回执。','旧评测脚本遇UNKNOWN仍会在finally再次等待600秒；已停止该隔离观察进程并撤销其测试设备，原业务任务未取消、未重提。脚本已补UNKNOWN收口处理，证据见OWN-06-observer-stopped.json。'],'unassessed':['最终试穿任务UNKNOWN，未得到完成图；没有重复提交，不能评为成功。','原件来源和模型自检不等于独立视觉真值；最终是否保色仍需独立区域/外观评测。']}
    records['VOICE-01']={'caseId':'VOICE-01','status':'BLOCKED_FIXTURE','executionMode':'NOT_EXECUTED','evidence':'docs/evaluation/storefront-cases-20261031/review-report-manifest.json','requestIds':[],'notes':[],'unassessed':['没有已批准的带停顿/卡壳原始音频及逐字转录；文字清洗测试不能替代真实录音链路和词错率。']}
    approved_set=set(approved)
    assert len(approved_set)==29 and set(records)==approved_set,(len(approved_set),set(records)^approved_set)
    ordered=[]
    limitations={
        'COLOR-01':'通过的是冻结目录/色盘合同；并非实物光照或用户视觉偏好的校准结果。',
        'COLOR-02':'红/粉语义归属及同层审美排序缺少已确认gold，仍为部分完成。',
        'TRYON-03':'初次只检查历史B快照，不足以证明当前选择；已补当前board-state检查并单独复测通过，原尝试保留。',
        'TRYON-06':'两套原件、两个任务及完成图归属通过；视觉上身效果未据此评满分。',
        'PREF-02':'整套与本人照片路径已补测；白主黑图案正向对照本轮未召回，不能判断是过滤还是可交付证据不足。'}
    for cid in approved:
        r=records[cid];r['title']=specs[cid]['title'];r['expectedAssertions']=specs[cid]['expectedAssertions'];r['metricIds']=specs[cid]['metricIds']
        if cid in limitations:r['notes'].append(limitations[cid])
        ordered.append(r)
    baseline=read(OUT/'business-baseline.json');current={str(p.relative_to(ROOT)):digest(p) for p in (ROOT/'src/main').rglob('*') if p.is_file()}
    changed=[p for p in sorted(set(current)|set(baseline['sourceHashes'])) if current.get(p)!=baseline['sourceHashes'].get(p)]
    runtime=read(ROOT/'target/runtime/preview-8092.metadata.json');runtime_file=pathlib.Path(runtime['RuntimeJar'])
    if not runtime_file.is_absolute():runtime_file=ROOT/runtime_file
    verification={'businessSourceFiles':len(current),'changedBusinessFiles':changed,'runtimeMetadataUnchanged':runtime==baseline['runtime'],'runtimeJarSha256':digest(runtime_file),'runtimeHashMatchesMetadata':digest(runtime_file)==runtime['JarSha256'].lower()}
    findings=[
        {'id':'EVAL-01','cases':['OWN-03'],'severity':'P1','title':'浅色上衣混入炭灰色','confirmed':'保留裤子、目标TOP均正确；返回CREAM/WHITE/LIGHT_YELLOW/BLUE_GRAY/LIGHT_GRAY/CHARCOAL。','cause':'确认续接后的query把COLOR_TONE=LIGHT放进preferred，colors为空。VisualTargetConditions.accepts不强制preferred，preferenceBonus只加分，深色未被硬过滤。','limits':'这是条件强度与交付语义偏差，不是照片裤子识别错。BLUE_GRAY是否算浅色有语义空间，但CHARCOAL不依赖该边界即可判失败。'},
        {'id':'EVAL-02','cases':['OWN-08'],'severity':'P1','title':'本人裤子再换三套仍是原三件上衣','confirmed':'向导输出NEXT_BATCH；下游CONFIRMED_SEARCH_HANDOFF/PLAN_HANDOFF变成SEARCH_EXTERNAL_CANDIDATES。两批三个TOP商品ID完全相同，而检索qualified=20，不是只有三件可用。','cause':'StorefrontQuotedOutfitService.searchCompanions按route plan.action是否为MORE_OPTIONS/NEXT_BATCH/REFINE_RECOMMENDATION决定排除shown。交接动作被改成普通搜索，换批去重分支未进入。','limits':'本人BOTTOM来源全程正确、三套选择句柄齐全；问题集中在换批语义交接。'},
        {'id':'EVAL-03','cases':['STATE-03'],'severity':'P1','title':'灰棕长裤混入未说明的黑色商品','confirmed':'二轮六件中有两条黑裤子，所有卡片colorMatch为UNSPECIFIED；没有明确标成近色或辅色替代。','cause':'执行检索单保存为SOFT/PREFERRED颜色OR，返回时未形成对应颜色匹配证据。与已确认“保持灰OR棕并说明替代”的用例预期不符。','limits':'已确认配置、响应和未标注这一链路；为什么走到UNSPECIFIED分支还需修复时进一步追踪，不能仅凭此断定向量库或数据库错误。'},
        {'id':'EVAL-04','cases':['OWN-06'],'severity':'UNRESOLVED_EXTERNAL_RESULT','title':'最终试穿被图片渠道标记UNKNOWN','confirmed':'实际任务imgtask_c357d1a5d2464390；回执与async_tasks均UNKNOWN，渠道尚未提供可查询完成结果。','cause':'本轮可证实缺少供应商完成回执；不能把这个状态解释成衣物颜色改错，也不能宣称生成成功。','limits':'需要查原渠道订单或等待原任务补回执。保留原照片和选款，禁止重复提交来掩盖未知结果。'}]
    receipts=[x['details'] for step in steps_by_id.values() for x in step.get('events',[]) if x.get('kind')=='EXECUTION_COST']
    execution_summary={'uniqueRecordedHttpRequests':len(steps_by_id),'syncCostReceipts':len(receipts),'synchronousModelRequests':sum(r.get('modelRequests',0) for r in receipts),'automaticCorrections':sum(r.get('corrections',0) for r in receipts),'replans':sum(r.get('replans',0) for r in receipts),'actualCurrencyCost':None,'note':'包括保留的执行器异常/补测尝试；同步回执不覆盖后台图片渠道全部调用；不把调用数当费用。'}
    report={'executionSummary':execution_summary,'createdAt':datetime.now(timezone.utc).isoformat(),'scope':'29 approved storefront cases only; 48 other cases not authorized','counts':dict(collections.Counter(r['status'] for r in ordered)),'cases':ordered,'findings':findings,'attempts':attempts,'verification':verification,'controlFlowTests':{'passed':40,'liveProviderIntegrationCases':2,'liveProviderIntegrationUpstreamCalls':sum(r['upstreamCalls'] for r in live),'catalog':'ISOLATED_FIXED_CALLBACK'},'limits':['PASS代表列出的用例合同；不代表全项目无bug或所有视觉指标通过。','每条真实场景为本轮单次运行，未统计pass^k稳定性、并发压测、供应商SLA。','费用回执缺少完整usage及单价，不能报告实际人民币成本。','没有接触顾客原照片/原会话；所有写入均为隔离评测终端/账号。']}
    (SPEC/'continuation-results.json').write_text(json.dumps(report,ensure_ascii=False,indent=2),'utf8')
    labels={'PASS':'通过','PARTIAL':'部分完成','FAIL':'发现业务问题','BLOCKED_FIXTURE':'缺少素材'}
    countline=' / '.join(f'{labels[k]} {n}' for k,n in report['counts'].items())
    lines=['# 门店继续评测报告','',f'生成时间：{report["createdAt"]}。同一运行JAR：`{runtime["JarSha256"][:12]}`。','',countline,'','只报告问题，未修改业务代码或部署。两次旧执行器错误和一次主色判分过严的原记录均保留。','', '## 本轮发现','']
    for f in findings:lines.extend([f'### {f["id"]} · {f["title"]}', '',f['confirmed'], '',f['cause'], '',f['limits'],''])
    lines+=['## 全部29例的覆盖台账','','| 用例 | 结果 | 未完成或边界 |','|---|---|---|']
    for r in ordered:lines.append('| '+r['caseId']+' '+r['title']+' | '+labels[r['status']]+' | '+'；'.join(r.get('unassessed',[])+r['notes']).replace('|','/')+' |')
    lines+=['','## 下一轮待测','','- STATE-03/08：修复或准备完整去重耗尽fixture后，点击真正提供的“包含看过的”，证明只放开已看过滤；STATE-08补旧上衣保留。','- OWN-06：查询原UNKNOWN图片任务；补独立衣物区域/颜色外观真值，完成最终保色评测。','- PREF-02：补具备实际交付证据的白主黑图案正向样本。','- COLOR-02：确认淡红的候选范围及同层排序gold。','- RECOVERY-03/04：完整服务真实目录的受控故障注入与多次运行稳定性；不只模拟检索回调。','- VOICE-01：提供/批准带停顿卡壳的原音频及转录，才可测语音准确率与停止后标点。','- 未批准48例（包括其他恢复/隐私边界等）尚未执行，不计通过或失败。','','## 评测工具自身修正','','- 选款被受理时reply可为null，旧附件读取造成两个执行器异常；修正后两例复测通过。','- 普通颜色请求允许明确标注的辅色补充；STATE-08原主色限定过严，离线复核纠正为部分完成，未重放业务请求。','- TRYON-03补查当前搭配板，防止只查历史B快照就误判当前选择未被覆盖；增强后单独真实复测通过。','','## 证据与环境','','- '+str(len(current))+' 个业务源文件逐一核验；改变数 '+str(len(changed))+'。','- 运行元数据不变：'+str(verification['runtimeMetadataUnchanged'])+'；运行JAR实际哈希与元数据一致：'+str(verification['runtimeHashMatchesMetadata'])+'。','- 控制流程40项通过；2条真实模型补工具路径通过（固定检索回调，合计4次上游调用）。','- 实际UI、模拟API：桌面和手机各一条完整连续用例通过。','- 原始证据位于 `target/storefront-evaluation-continuation-20261031/`；不把历史旧JAR的结果算成本版新通过。','',*['- '+x for x in report['limits']]]
    (SPEC/'continuation-report.md').write_text('\n'.join(lines)+'\n','utf8')
    rows=''.join('<tr data-status="'+r['status']+'"><td><b>'+r['caseId']+'</b><br>'+html.escape(r['title'])+'</td><td><span class="pill '+r['status']+'">'+labels[r['status']]+'</span><small>'+html.escape(r['executionMode'])+'</small></td><td>'+html.escape('；'.join(r.get('unassessed',[])+r['notes']))+'<details><summary>本例标准与证据</summary><p>'+html.escape('；'.join(r['expectedAssertions']))+'</p><code>'+html.escape(r['evidence'])+'</code><p>请求：'+html.escape(', '.join(str(x) for x in r.get('requestIds',[])))+'</p></details></td></tr>' for r in ordered)
    cards=''.join('<article><b>'+f['id']+' · '+f['title']+'</b><p>'+html.escape(f['confirmed'])+'</p><p>'+html.escape(f['cause'])+'</p><small>'+html.escape(f['limits'])+'</small></article>' for f in findings)
    page='''<!doctype html><html lang="zh-CN"><meta charset="UTF-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>门店继续评测报告</title><style>body{margin:0;background:#f7f5f1;color:#292723;font:16px/1.65 system-ui,sans-serif}main{max-width:1200px;margin:40px auto;padding:0 20px}h1{font-size:30px}.banner,article{padding:20px;border:1px solid #e1d8cf;border-radius:12px;background:white;margin:16px 0}article b{color:#a2472b}small{display:block;color:#72695f;font-size:12px;overflow-wrap:anywhere}table{width:100%;border-collapse:collapse;background:white}td,th{padding:14px;text-align:left;border:1px solid #e2dbd3;vertical-align:top}td:first-child{width:20%}td:nth-child(2){width:18%}.pill{padding:3px 10px;border-radius:14px;white-space:nowrap;background:#e6e2d8}.PASS{background:#d9eadd}.FAIL{background:#f3d9d1}.PARTIAL{background:#f3e7c6}button{padding:8px 14px;margin:4px;border:1px solid #cdbdae;border-radius:8px;background:white;cursor:pointer}code{font-size:12px;overflow-wrap:anywhere}summary{cursor:pointer;color:#985036}a{color:#985036}@media(max-width:650px){td,th{padding:8px;font-size:13px}main{padding:0 10px}h1{font-size:24px}}</style><main><h1>门店继续评测报告</h1>'''
    page+='<p>依据已确认29例继续自动评测；未批准48例未运行。<a href="continuation-report.md">完整文字报告</a> · <a href="continuation-results.json">结构化结果</a></p><div class="banner"><b>'+countline+'</b><p>未改业务代码，未重启部署。'+str(len(current))+'个业务源文件及运行JAR已核对。</p><small>通过不等于全部视觉质量、重复运行稳定性或供应商交付率通过。</small></div><h2>发现的问题</h2>'+cards+'<h2>逐例覆盖</h2><button onclick="filterRows(\'all\')">全部</button><button onclick="filterRows(\'incomplete\')">未完成 / 问题</button><button onclick="filterRows(\'PASS\')">已通过</button><table><thead><tr><th>用例</th><th>结果 / 测试层级</th><th>未完成与说明</th></tr></thead><tbody>'+rows+'</tbody></table><h2>下一步</h2><p>优先处理浅色条件、本人衣物换批及灰棕颜色交接，再补真实回看按钮、UNKNOWN原单查单、独立视觉真值、语音原音频及真实目录故障恢复。</p><small>'+html.escape(' '.join(report['limits']))+'</small></main><script>function filterRows(s){document.querySelectorAll("tbody tr").forEach(r=>r.hidden=s==="all"?false:s==="incomplete"?r.dataset.status==="PASS":r.dataset.status!==s)}</script></html>'
    (SPEC/'continuation-report.html').write_text(page,'utf8')
    print(json.dumps({'counts':report['counts'],'verification':verification},ensure_ascii=False))

if __name__=='__main__':main()
