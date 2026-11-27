"""Build a public-safe release report from completed local regression evidence."""
import argparse
import hashlib
import html
import json
import pathlib
import re
from datetime import datetime,timedelta,timezone

ROOT=pathlib.Path(__file__).resolve().parents[1]
p=argparse.ArgumentParser();p.add_argument('--live',type=pathlib.Path,required=True);p.add_argument('--evaluation',type=pathlib.Path,required=True);a=p.parse_args()
live=json.loads((a.live/'report.json').read_text('utf-8'))
evaluation=json.loads((a.evaluation/'results.json').read_text('utf-8'))
runtime=json.loads((ROOT/'target/runtime/preview-8092.metadata.json').read_text('utf-8-sig'))
if not live.get('catalogUnchanged') or not all(c.get('passed') for c in live['cases']):raise SystemExit('Live regression is incomplete or failed')
if len(evaluation['cases'])!=4 or any(c['status']!='PASS' for c in evaluation['cases']):raise SystemExit('Representative evaluation is incomplete or failed')
if not live['runtime']['JarSha256']==evaluation['runtime']['JarSha256']==runtime['JarSha256']:raise SystemExit('Reports refer to different binaries')
if hashlib.sha256(pathlib.Path(runtime['RuntimeJar']).read_bytes()).hexdigest()!=runtime['JarSha256']:raise SystemExit('Running artifact fingerprint mismatch')
log=(ROOT/'target/quote-color-repair-20261031-release-test.log').read_text('utf-8',errors='replace')
matches=re.findall(r'Tests run: (\d+), Failures: (\d+), Errors: (\d+), Skipped: (\d+)',log)
if not matches or 'BUILD SUCCESS' not in log:raise SystemExit('No successful backend verification')
backend=tuple(map(int,matches[-1]));assert backend[1:3]==(0,0)
front=(ROOT/'target/quote-color-repair-20261031-frontend.log').read_text('utf-8',errors='replace')
front_pass=re.search(r'# pass (\d+)',front);front_fail=re.search(r'# fail (\d+)',front)
if not front_pass or not front_fail or int(front_fail[1]):raise SystemExit('No successful frontend verification')
labels={'gray-brown-required-and-clear':'灰／棕长裤：升级严格条件、允许旧款、清颜色及按钮续接','precise-color-remains-strict':'精确炭灰色：证据不足不放宽，并说明原因','two-pants-choice':'引用两条裤子：选择、原图绑定与重复提交保护','two-tops-choice':'引用两件上衣：选择、原图绑定与重复提交保护'}
rows=[{'name':labels.get(c['name'],c['name']),'status':'PASS','checks':len(c['checks'])} for c in live['cases']]
rows += [{'name':c['caseId']+'：'+{'SEARCH-02':'蓝色牛仔长裤','COLOR-04':'红／蓝上衣双分支','PREF-01':'长期上衣黑色偏好持久化','OUTFIT-02':'白上衣＋深色长裤两套'}[c['caseId']],'status':c['status'],'checks':len(c['checks'])} for c in evaluation['cases']]
history=[]
for file in sorted(a.live.parent.glob('live-attempt-*/report.json')):
 d=json.loads(file.read_text('utf-8'));history.append({'attempt':file.parent.name,'cases':[{'name':labels.get(c['name'],c['name']),'passed':c.get('passed'),'error':c.get('error')} for c in d['cases']]})
summary={'at':datetime.now(timezone(timedelta(hours=8))).isoformat(),'scope':'TARGETED_REPAIR_REGRESSION_NOT_ALL_77_CASES','jarSha256':runtime['JarSha256'],'backendTests':backend[0],'frontendTests':int(front_pass[1]),'liveScenarios':rows,'catalogUnchanged':True,'earlierAttempts':history,'cost':'UNKNOWN_NOT_ZERO','limits':['引用用例验证了选择及来源绑定，没有上传人物照、没有付费试穿；不代表完整试穿交付或外观质量通过。','普通色系匹配使用可信目录标注，并非实物颜色测量。','本报告不替代初轮29项审核范围里尚未接入的语音、故障注入和视觉质量评测。']}
out=ROOT/'target/quote-color-repair-20261031';(out/'release-summary.json').write_text(json.dumps(summary,ensure_ascii=False,indent=2),encoding='utf-8')
esc=lambda v:html.escape(str(v))
page='''<!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>引用与颜色修复验收</title><style>body{font:16px/1.65 system-ui;max-width:1050px;margin:36px auto;padding:0 20px;color:#292622}h1{font-size:28px}td,th{padding:12px;text-align:left;border-bottom:1px solid #ddd}table{border-collapse:collapse;width:100%}p,td{overflow-wrap:anywhere}.ok{color:#267343}</style><h1>引用与颜色修复验收</h1>'''
page+='<p>'+esc(summary['at'])+'；本地门店8092已部署。JAR：'+esc(runtime['JarSha256'][:12])+'</p>'
page+='<p><strong class="ok">'+str(backend[0])+'项相关后端测试、'+front_pass[1]+'项前端测试、8类真实服务回归通过。</strong></p>'
page+='<p>引用有歧义时返回原图选择按钮；普通色系使用可信目录主色证据，精确色号保留严格核验；允许重复的授权在同一任务继续有效，切换任务或明确撤销时清除。</p>'
page+='<table><tr><th>真实回归场景</th><th>结果</th><th>检查项</th></tr>'+''.join('<tr><td>'+esc(c['name'])+'</td><td class="ok">通过</td><td>'+str(c['checks'])+'</td></tr>' for c in rows)+'</table>'
page+='<p>没有改写商品颜色审核档案，没有把缺失档案伪造为已审核，也没有修改你的个人账号记录。</p>'
page+='<details><summary>此前尝试及修复过程（保留原始证据）</summary><ul>'
for attempt in history:
 failed=[c for c in attempt['cases'] if c.get('passed') is not True]
 page+='<li>'+esc(attempt['attempt'])+'：'+('全部通过' if not failed else '；'.join(esc(c['name']+'：'+str(c.get('error') or '未完成')) for c in failed))+'</li>'
page+='</ul><p>首轮返回商品但严格颜色合同仍为PREFERRED，继续修复了换批复用旧快照。第二轮清颜色时误要求重新授权重复，补了同一任务的授权保留。早期引用脚本幂等重放未兼容直接返回缓存响应，也已修正，原始尝试未删除。</p></details>'
page+='<ul>'+''.join('<li>'+esc(s)+'</li>' for s in summary['limits'])+'</ul><p>模型调用费用因缺少完整账单数据而未知，不按0元计算。<a href="first-evaluation.html">查看初轮评测报告</a></p></html>'
target=ROOT/'docs/evaluation/storefront-cases-20261031/repair-verification.html';target.write_text(page,encoding='utf-8')
print(json.dumps({'html':str(target),'backend':backend[0],'frontend':int(front_pass[1]),'liveScenarios':len(rows)},ensure_ascii=False))
