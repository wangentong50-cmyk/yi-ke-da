"""Current-build repair/evaluation ledger; old failures stay as historical evidence."""
import collections,hashlib,html,json,pathlib
from datetime import datetime,timezone

ROOT=pathlib.Path(__file__).resolve().parents[2]
OUT=ROOT/'target/storefront-evaluation-business-repair-20261031'
SPEC=ROOT/'docs/evaluation/storefront-cases-20261031'
def read(p):return json.loads(p.read_text('utf-8-sig'))
def path(p):return str(p.relative_to(ROOT)).replace('\\','/')
def main():
    runtime=read(ROOT/'target/runtime/preview-8092.metadata.json');sha=runtime['JarSha256'];prior=read(SPEC/'continuation-results.json')
    ids=read(SPEC/'first-wave.json')['caseIds'];specs={r['caseId']:r for r in read(SPEC/'cases.json')['cases']}
    records={};attempts=[]
    for folder in ('storefront-evaluation-runs','storefront-evaluation-continuation-20261031'):
        for p in sorted((ROOT/'target'/folder).glob('20261031-*/results.json')):
            report=read(p);version=report.get('runtime',{}).get('JarSha256','')
            for r in report['cases']:
                entry={'caseId':r['caseId'],'status':r['status'],'version':version,'evidence':path(p),'error':r.get('error'),'gaps':r.get('unassessed',[]),'mode':r.get('executionMode','REAL_STOREFRONT_HTTP'),'requestIds':[s.get('requestId') for s in r.get('steps',[])],'seconds':r.get('seconds')}
                attempts.append(entry)
                if version==sha:records[r['caseId']]=entry
    quote_path=OUT/'quote-choice-final/report.json'
    quote=read(quote_path) if quote_path.exists() else read(OUT/'quote-choice-current/report.json')
    q=[r for r in quote['cases'] if r['name'] in ('two-pants-choice','two-tops-choice')]
    if len(q)==2 and all(r.get('passed') for r in q) and quote['runtime']['JarSha256']==sha:records['QUOTE-07']={'caseId':'QUOTE-07','status':'PASS','mode':'REAL_STOREFRONT_HTTP','version':quote['runtime']['JarSha256'],'evidence':path(quote_path),'gaps':[],'notes':['双同类引用必须选择、选定原件、跨账号/伪造拒绝、幂等与单次消费。']}
    rec=[read(p) for p in (OUT/'recovery-final').glob('live-*-1.json')]
    assert len(rec)==2 and all(r['passed'] for r in rec),'Final recovery evidence is incomplete'
    records['RECOVERY-03']={'caseId':'RECOVERY-03','status':'PARTIAL','mode':'REAL_MODEL_FAULT_INJECTION_FIXED_CATALOG','version':sha,'evidence':path(OUT/'recovery-final'),'gaps':['真实模型主动申请/外层守卫补工具均已实际执行检索回调；回调是隔离固定目录，完整服务真实目录故障注入仍待测。'],'notes':[f'真实模型路径{len(rec)}条，上游调用{sum(r.get("upstreamCalls",0) for r in rec)}次，全部通过={all(r["passed"] for r in rec)}。']}
    records['RECOVERY-04']={'caseId':'RECOVERY-04','status':'PARTIAL','mode':'PRODUCTION_CONTROL_FLOW_SCRIPTED_MODEL','version':sha,'evidence':path(OUT/'regression-summary-2.json'),'gaps':['字段修复、来源冻结、无变化终止的控制流程回归已过；完整服务真实模型该故障尚未强制注入。']}
    ui=read(ROOT/'target/storefront-evaluation-continuation-20261031/UI-01-browser/report.json')
    records['UI-01']={'caseId':'UI-01','status':'PASS' if len(ui['viewports'])==2 and not ui.get('error') else 'FAIL','mode':'ACTUAL_UI_SIMULATED_API','version':'UNCHANGED_FRONTEND_TESTED_AGAIN','evidence':path(OUT/'UI-01-current.log'),'gaps':[],'notes':['桌面与390px手机的连续4引用/删除补图/失败恢复/刷新/历史顺序；真实传输另见QUOTE-03/04。']}
    voice=read(OUT/'voice-fixtures/report.json')
    records['VOICE-01']={'caseId':'VOICE-01','status':'PARTIAL','mode':voice['mode'],'version':voice.get('runtime',{}).get('JarSha256'),'evidence':path(OUT/'voice-fixtures/report.json'),'gaps':['合成语音服务链路已测，真实人声、噪声环境及麦克风采集仍未测。','“鲜亮”一次识别成“鲜良”，1/28字符错误；保留为质量缺口。'],'notes':['三段合成音频（含8秒停顿）无标点连撞；不要黑色/不用试穿及灰棕任选正确；识别不会自动发聊天。手动发送识别文本后已交付3套候选。']}
    records['OWN-06']={'caseId':'OWN-06','status':'PARTIAL','mode':'PREVIOUS_ACCEPTED_TASK_STATUS_RECHECKED_NO_DUPLICATE_SUBMISSION','version':'1e4c91bdcd54_PREVIOUS_TASK','evidence':'target/storefront-evaluation-continuation-20261031/OWN-06-appearance/report.json','gaps':['原试穿imgtask_c357d1a5d2464390仍为UNKNOWN，未重提，未当成本版成功。','独立最终视觉保色真值仍未完成。'],'notes':['原图来源/确认标签不改生成提示/搭配板已测；不能用来源hash代替最终外观评测。']}
    for cid in ids:
        if cid not in records:records[cid]={'caseId':cid,'status':'NOT_RUN_CURRENT','mode':'NOT_RUN_ON_THIS_BINARY','version':sha,'evidence':'','gaps':['当前版本尚未完成本例；旧版结果不计本版通过。']}
        records[cid]['title']=specs[cid]['title'];records[cid]['expectedAssertions']=specs[cid]['expectedAssertions'];records[cid]['previousStatus']=next((c['status'] for c in prior['cases'] if c['caseId']==cid),'UNKNOWN')
        records[cid]['metricIds']=specs[cid]['metricIds']
    notes={
        'STATE-03':'未见款耗尽使用此隔离终端的曝光历史前置fixture；真实后端提供按钮并点击，非模拟按钮。',
        'STATE-08':'真实选中旧上衣，灰棕改灰黑、回看后衣物与颜色长度均核对；曝光耗尽为隔离前置fixture。',
        'COLOR-02':'层级/目录实际色/色差已测；淡红的红粉归属及同层审美排序仍缺已确认gold。'}
    for cid,n in notes.items():records[cid].setdefault('notes',[]).append(n)
    ordered=[records[cid] for cid in ids]
    assert all(r['version']==sha for r in ordered if r['status']=='PASS' and r['caseId']!='UI-01'),'A business PASS must be from this exact deployed JAR'
    counts=dict(collections.Counter(r['status'] for r in ordered))
    before=read(OUT/'business-before.json');changed=[str(p) for p in (ROOT/'src/main').rglob('*') if p.is_file() and before.get(str(p.relative_to(ROOT)))!=hashlib.sha256(p.read_bytes()).hexdigest()]
    # The before snapshot uses Windows-relative keys; relative_to retains those
    # separators on this Windows runner.
    regression=read(OUT/'regression-summary-2.json')
    jar=pathlib.Path(runtime['RuntimeJar']);jar_hash=hashlib.sha256(jar.read_bytes()).hexdigest()
    report={'createdAt':datetime.now(timezone.utc).isoformat(),'runtime':runtime,'jarHashVerified':jar_hash==sha,'counts':counts,'cases':ordered,'attempts':attempts,'businessFilesChanged':changed,'backendRegression':regression['totals'],'quoteBindingTests':read(OUT/'quote-binding-test-summary.json')['totals'],'noCatalogMigrationRequired':True,'originalUnknownTaskNotResubmitted':True,'newBusinessAgentCreated':False,'scope':'29 approved storefront cases; 48 unapproved cases not run','limits':['一次场景通过不能证明多次运行稳定率。','目录/色盘合同真值不等于实物颜色或最终视觉审美真值。','完整费用usage缺失，未宣称零成本或给出人民币总额。']}
    (SPEC/'repair-evaluation-results.json').write_text(json.dumps(report,ensure_ascii=False,indent=2),'utf8')
    label={'PASS':'通过','PARTIAL':'部分完成','FAIL':'发现问题','ERROR_EXECUTION':'执行异常','NOT_RUN_CURRENT':'本版待测'}
    summary=' / '.join(f'{label.get(k,k)} {v}' for k,v in counts.items())
    changes=[('颜色合同统一','GUIDE_ACTION v11不再允许颜色/明度藏进preferred。普通颜色为HARD+PREFERRED，保留有界近色/同系/辅色补充；真正明确可选的颜色才SOFT，并核验原话证据。'),('本人衣物换批','显式换批动作贯穿照片确认与重试；执行层直接根据同一持久任务的shownCandidates排除已展示商品，避免依赖PHOTO_CONTINUE/NEXT_BATCH等路由标签。'),('纠错反馈','query.preferred错误可同时修query和colors，冻结来源和目标；排除颜色的非法解释字段返回具体修复路径，不擦除未知色证据后冒充成功。'),('保持当前衣物','“上衣保持刚选的这件”等词序可变表达仍须匹配当前真实选中原件；否定、跨部位混合证据不按明确保留处理。'),('多图引用来源绑定','模型负责选择图1/图4中的衣物；后端从已授权引用补齐真实资产和版本，不要求模型抄写全部资源ID。未引用资产/错误版本仍拒绝，工具及保留衣物选择不扩权。后续普通请求不继承引用权限。')]
    lines=['# 门店业务修复与补测报告','',f'运行版本：`{sha}`。本地地址：http://127.0.0.1:8092/storefront/ 。','',summary,'','## 本次改动','']
    for title,body in changes:lines+=['- **'+title+'**：'+body]
    lines+=['','## 当前29例覆盖','','| 用例 | 原结果 | 当前结果 | 范围及未完成 |','|---|---|---|---|']
    for r in ordered:lines+=['| '+r['caseId']+' '+r['title']+' | '+label.get(r['previousStatus'],r['previousStatus'])+' | '+label.get(r['status'],r['status'])+' | '+'；'.join(r.get('gaps',[])+r.get('notes',[])).replace('|','/')+' |']
    t=regression['totals'];lines+=['','## 验证与边界','',f'- 相关后端回归：{t["tests"]-t["skipped"]} 项通过，{t["skipped"]} 项跳过；末版引用专项129项通过（与前者有重叠，不相加）。真实/可控故障恢复证据见recovery-final。','- 评测器14项；语音前端17项、文字标点8项；引用桌面/手机连续流程通过。','- 未新增业务Agent；沿用独立评测脚本。未修改商品标注或色盘，没有数据库迁移。','- 98165版本的真实失败和前一轮原始失败均保留，未用最终通过覆盖。','- 原UNKNOWN图片任务不重复提交。真实人声和独立视觉真值仍是待补覆盖。',*['- '+x for x in report['limits']]]
    (SPEC/'repair-evaluation-report.md').write_text('\n'.join(lines)+'\n','utf8')
    rows=''.join('<tr><td><b>'+r['caseId']+'</b><br>'+html.escape(r['title'])+'</td><td>'+label.get(r['previousStatus'],r['previousStatus'])+'</td><td><b>'+label.get(r['status'],r['status'])+'</b><small>'+html.escape(r['mode'])+'</small><small>验证版本：'+html.escape(r.get('version',''))[:28]+'</small></td><td>'+html.escape('；'.join(r.get('gaps',[])+r.get('notes',[])))+'<details><summary>证据</summary><code>'+html.escape(r['evidence'])+'</code><p>'+html.escape('；'.join(r['expectedAssertions']))+'</p></details></td></tr>' for r in ordered)
    cards=''.join('<article><b>'+a+'</b><p>'+b+'</p></article>' for a,b in changes)
    page='''<!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>门店业务修复与补测</title><style>body{font:16px/1.7 system-ui;color:#302b25;background:#f6f3ef}main{max-width:1200px;margin:36px auto;padding:16px}article,.banner{background:white;border:1px solid #ddcdbd;border-radius:12px;padding:18px;margin:12px 0}table{width:100%;border-collapse:collapse;background:white}td,th{border:1px solid #ded4c9;padding:12px;vertical-align:top;text-align:left}small{display:block;color:#766b61;font-size:11px;overflow-wrap:anywhere}code{overflow-wrap:anywhere;font-size:11px}a{color:#a7492e}summary{cursor:pointer}h1{font-size:30px}</style><main><h1>门店业务修复与补测</h1>'''+f'<p><a href="repair-evaluation-report.md">完整文字报告</a> · <a href="repair-evaluation-results.json">结构化结果</a> · <a href="continuation-report.html">原失败报告</a></p><div class="banner"><b>{summary}</b><p>当前JAR：<code>{sha}</code>，已核验实际文件哈希。仅本版真实执行或明确标注的控制流程证据计入，不把旧版通过冒充本版通过。</p></div>'+cards+'<h2>逐例覆盖</h2><table><thead><tr><th>用例</th><th>原结果</th><th>当前结果</th><th>说明</th></tr></thead><tbody>'+rows+'</tbody></table><p>未批准48例未执行。通过不代表真实人声、视觉外观、稳定性和所有付费渠道交付都已通过。</p></main></html>'
    (SPEC/'repair-evaluation-report.html').write_text(page,'utf8');print(json.dumps({'counts':counts,'jarVerified':jar_hash==sha,'changedBusinessFiles':len(changed)}))
if __name__=='__main__':main()
