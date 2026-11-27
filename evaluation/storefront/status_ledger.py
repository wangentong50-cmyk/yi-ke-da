"""Create a case ledger without treating old or indirect evidence as a new PASS."""
import json
from collections import Counter
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SPEC = ROOT / 'docs/evaluation/storefront-cases-20261031'
OUT = ROOT / 'target/storefront-eval-20261101'


def read(path):
    return json.loads(path.read_text(encoding='utf-8-sig'))


def main():
    cases = read(SPEC / 'cases.json')['cases']
    historical = {c['caseId']: c for c in read(SPEC / 'repair-evaluation-results.json')['cases']}
    batches = [
        OUT.parent / 'storefront-evaluation-runs/20261101-112323-c33aa6/results.json',
        OUT.parent / 'storefront-evaluation-continuation-20261031/20261101-112023-414978/results.json',
        OUT.parent / 'storefront-evaluation-continuation-20261031/20261101-113319-5d6341/results.json',
        OUT.parent / 'storefront-evaluation-continuation-20261031/20261101-115323-779376/results.json',
        OUT.parent / 'storefront-evaluation-continuation-20261031/20261101-120223-42e014/results.json',
        OUT.parent / 'storefront-evaluation-continuation-20261031/20261101-120414-06d274/results.json',
        OUT.parent / 'storefront-evaluation-continuation-20261031/20261101-163031-4ee493/results.json',
        OUT.parent / 'storefront-evaluation-continuation-20261031/20261101-163920-9b838c/results.json',
        OUT.parent / 'storefront-evaluation-continuation-20261031/20261101-181750-1691b1/results.json',
        OUT.parent / 'storefront-evaluation-continuation-20261031/20261101-182404-4e964b/results.json',
        OUT.parent / 'storefront-evaluation-continuation-20261031/20261101-183601-a7a0f9/results.json',
        # The interrupted run persisted only completed cases in results.json;
        # do not count its separate RUNNING per-case files as completed.
        OUT.parent / 'storefront-evaluation-continuation-20261031/20261102-001333-eca2df/results.json',
        OUT.parent / 'storefront-evaluation-continuation-20261031/20261102-095659-cc16da/results.json',
    ]
    batches.extend(sorted((OUT / 'extra-live').glob('*/results.json')))
    batches.extend(sorted((OUT / 'device-restart').glob('*/results.json')))
    batches.extend(sorted((OUT / 'partial-ready').glob('*/results.json')))
    batches.append(OUT / 'entry-refresh/20261102-103505/results.json')
    # Only completed feedback reports with the correct UI endpoint are counted;
    # the earlier endpoint-mismatch probe is retained but is not a product fail.
    for directory in sorted((OUT / 'feedback').glob('*')):
        if not directory.is_dir() or directory.name == '20261102-100448':continue
        path=directory/('rescored.json' if directory.name=='20261102-101118' else 'results.json')
        if path.exists():batches.append(path)
    for directory in sorted((OUT / 'temp-preference').glob('*')):
        if directory.is_dir():
            batches.extend(path for path in (directory/'results.json',directory/'rescored-v2.json') if path.exists())
    fresh = {}
    for path in batches:
        if path.exists():
            batch = read(path)
            for row in batch['cases']:
                fresh[row['caseId']] = {'status': row['status'], 'evidence': str(path.relative_to(ROOT)),
                                        'runtimeJarSha256':batch.get('runtime',{}).get('JarSha256') or row.get('runtime',{}).get('JarSha256'),
                                        'unassessed': row.get('unassessed', [])}
    matrix_path = OUT / 'expanded-matrix/matrix-report.json'
    matrix = {row['name']:row for row in read(matrix_path)['cases']} if matrix_path.exists() else {}
    quote_path = OUT / 'current-quote-color/report.json'
    if not quote_path.exists():quote_path = OUT / 'quote-color-repair/report.json'
    quote_report = read(quote_path) if quote_path.exists() else {}
    quote_cases = {row['name']:row for row in quote_report.get('cases',[])}
    # A related matrix episode is useful evidence but does not establish that
    # every assertion in the separately designed reviewed case was exercised.
    matrix_support = {'SEARCH-04':['shirt-refine'], 'SEARCH-05':['plain-white'],
                      'SEARCH-06':['unverifiable-detail'], 'OUTFIT-03':['three-slots'],
                      'STATE-01':['single-to-outfit','outfit-to-single'], 'STATE-02':['scene-switch']}
    auxiliary_support = {
        'PREF-03': ('current-memory/memory-report.json','member-long-term-and-temporary-scopes'),
        'PREF-04': ('current-memory/memory-report.json','member-long-term-and-temporary-scopes'),
        'QUOTE-08': ('current-guard/guard-report.json','idempotency-ownership-and-browser'),
    }
    rows = []
    for case in cases:
        cid = case['caseId']
        row = {'caseId': cid, 'title': case['title'], 'family': case['family'],
               'historicalStatus': historical.get(cid, {}).get('status', 'NOT_IN_PRIOR_29'),
               'currentStatus': 'PAUSED_BY_USER' if cid.startswith('VOICE-') else 'NOT_RUN_AS_REVIEWED_CASE'}
        if cid in fresh and not cid.startswith('VOICE-'):
            row.update(currentStatus=fresh[cid]['status'], evidence=fresh[cid]['evidence'],
                       runtimeJarSha256=fresh[cid]['runtimeJarSha256'],
                       unassessed=fresh[cid]['unassessed'])
        if cid == 'UI-01':
            ui_path = OUT.parent / 'storefront-evaluation-continuation-20261031/UI-01-browser/report.json'
            if ui_path.exists():
                ui = read(ui_path)
                if len(ui.get('viewports', [])) >= 2 and all(v.get('status') == 'PASS' for v in ui['viewports']):
                    row.update(currentStatus='PARTIAL', evidence=str(ui_path.relative_to(ROOT)),
                               unassessed=['桌面及移动端真实页面通过；API为模拟，未在本用例验证真实后端。'])
        if cid in {'UI-02', 'UI-03'}:
            ui_more = OUT / 'ui-quotes-20261101-2.json'
            if ui_more.exists() and len(read(ui_more).get('tests', [])) >= 3 and all(t.get('status') == 'PASS' for t in read(ui_more)['tests']):
                row.update(currentStatus='PARTIAL', evidence=str(ui_more.relative_to(ROOT)),
                           unassessed=['桌面及移动端真实页面的放大和延迟图检查通过；API为模拟，真实后端尚未逐项验证。'])
        if cid == 'UI-05':
            ui_update = OUT / 'ui-update-20261101-2.json'
            if ui_update.exists() and read(ui_update).get('pass') == 21 and read(ui_update).get('fail') == 0:
                row.update(currentStatus='PARTIAL', evidence=str(ui_update.relative_to(ROOT)),
                           unassessed=['更新提示、草稿及按钮守卫已测试；未独立覆盖 IME 与真实服务故障。'])
        if cid == 'UI-04':
            ui_scroll = OUT / 'ui-scroll-20261102.log'
            if ui_scroll.exists():
                log = ui_scroll.read_text(encoding='utf-8', errors='replace')
                if 'PASS 1365x900' in log and 'PASS 390x844' in log and 'fail 0' in log:
                    row.update(currentStatus='PARTIAL', evidence=str(ui_scroll.relative_to(ROOT)),
                               unassessed=['桌面和手机历史阅读、后台图、进度及尺寸变化已测；API模拟，长输入增长未完整覆盖；语音按用户要求暂缓。'])
        if cid == 'COLOR-08':
            color_variants = OUT / 'color-samples/20261102-103407/results.json'
            if color_variants.exists():
                samples = {v.get('name'):v for v in read(color_variants).get('cases',[])}
                if all(samples.get(name,{}).get('status') == 'PARTIAL' and samples[name].get('products')
                       for name in ('dark-green','light-purple')):
                    row.update(currentStatus='PARTIAL', evidence=str(color_variants.relative_to(ROOT)),
                               runtimeJarSha256=read(color_variants).get('runtime',{}).get('JarSha256'),
                               unassessed=['深绿和浅紫有已标注的替代结果，实际观感及同层排序缺独立金标；浅蓝和米白见其他颜色样本。'])
        if cid == 'STATE-05':
            state_probe = OUT / 'task-state-20261102/report.json'
            if state_probe.exists() and read(state_probe).get('checks',{}).get('completed') is True:
                row.update(currentStatus='PARTIAL', evidence=str(state_probe.relative_to(ROOT)),
                           unassessed=['真实文本续接和隔离注入的交付恢复已检查；按钮和主模型入口尚未在同等初始快照逐项对照。'])
        if cid == 'ENTRY-02':
            member_path = OUT / 'member-parent-20261101-5.json'
            if member_path.exists() and read(member_path).get('passed'):
                row.update(currentStatus='PARTIAL', evidence=str(member_path.relative_to(ROOT)),
                           unassessed=['已验证会员偏好保存、重登和另一会员隔离；没有完整检查账号切换后的照片和选款。'])
        if cid in {'PREF-01', 'PREF-06'}:
            member_path = OUT / 'member-parent-20261101-5.json'
            if member_path.exists():
                mr = read(member_path); mc = mr.get('checks', {})
                needs = {'PREF-01': ['hard_black_top_saved_with_source_and_parent_scope', 'logout_login_new_journey_retains_personal_preferences', 'outerwear_is_a_separate_scope'],
                         'PREF-06': ['guest_to_member_bound_to_empty_personal_profile', 'different_member_does_not_inherit_preferences']}
                if mr.get('passed') and all(mc.get(k) for k in needs[cid]):
                    row.update(currentStatus='PARTIAL', evidence=str(member_path.relative_to(ROOT)),
                               unassessed=['重登后上衣检索及外套独立范围已验证；尚未独立覆盖裤子类别边界。' if cid == 'PREF-01' else '已验证空个人资料和不同会员隔离，未逐项检查游客已有偏好的迁移规则。'])
        recovery_path = OUT / 'color-recovery-20261101-2/report.json'
        if cid == 'RECOVERY-06' and recovery_path.exists():
            rc = read(recovery_path).get('checks', {})
            if all(rc.get(k) is True for k in ('retry_returns_browser_workflow_envelope', 'same_durable_raw_request_and_quote_restored', 'unmarked_request_cannot_be_replayed')):
                row.update(currentStatus='PARTIAL', evidence=str(recovery_path.relative_to(ROOT)),
                           unassessed=['已验证授权重试保留原话和引用；尚未受控注入技术故障并验证保留旧结果。'])
        delivery_path = OUT / 'delivery-20261101-3/report.json'
        if cid in {'STATE-06', 'STATE-07'} and delivery_path.exists():
            dc = read(delivery_path).get('checks', {})
            if all(dc.get(k) is True for k in ('old_blue_condition_not_reintroduced_at_delivery','source_bound_retry_returns_real_boards_with_same_own_top','previous_results_still_in_timeline')):
                row.update(currentStatus='PARTIAL', evidence=str(delivery_path.relative_to(ROOT)),
                           unassessed=['已验证旧颜色不污染新结果、重试保留原件及旧消息；尚未覆盖旧请求延迟交付或受控故障。'])
        live_recovery = OUT / 'recovery-live-20261101-2/live-summary.json'
        if cid in {'RECOVERY-01', 'RECOVERY-02', 'RECOVERY-03', 'RECOVERY-05'} and live_recovery.exists():
            injected = {v['case']: v for v in read(live_recovery)}
            need = {'RECOVERY-01': ['planner-format'], 'RECOVERY-02': ['main-length', 'main-black'],
                    'RECOVERY-03': ['scope'], 'RECOVERY-05': ['scope']}[cid]
            if all(injected.get(v, {}).get('passed') is True for v in need):
                row.update(currentStatus='PARTIAL', evidence=str(live_recovery.relative_to(ROOT)),
                           unassessed=['隔离真实模型故障注入和模拟工具已通过；未覆盖本用例全部故障类型及真实门店目录。'])
        if cid == 'RECOVERY-04':
            targeted = OUT / 'targeted-contracts-20261101.log'
            if targeted.exists() and 'Tests run: 160, Failures: 0, Errors: 0, Skipped: 0' in targeted.read_text(encoding='utf-8',errors='replace'):
                row.update(currentStatus='PARTIAL', evidence=str(targeted.relative_to(ROOT)),
                           unassessed=['结构化修复边界的隔离测试通过；未覆盖全部故障类型的真实门店链路。'])
        quote_all = OUT / 'quote-all-20261101-2/report.json'
        if cid in {'QUOTE-02', 'QUOTE-05', 'QUOTE-06', 'QUOTE-08'} and quote_all.exists():
            qr = read(quote_all); qc = qr.get('checks', {})
            requirements = {
                'QUOTE-02': ['two_catalog_quotes_compose_exact_items_without_paid_task', 'timeline_preserves_multiple_quotes'],
                'QUOTE-05': ['new_composed_result_can_be_quoted_again'],
                'QUOTE-06': ['unselected_outfit_candidate_has_exact_frozen_garment_sources'],
                'QUOTE-08': ['five_quotes_rejected_before_execution', 'duplicate_quotes_rejected_before_execution', 'one_invalid_source_rejects_the_entire_request', 'other_account_cannot_reference_the_first_account_images'],
            }
            if all(qc.get(key) is True for key in requirements[cid]):
                gaps = {'QUOTE-05': ['未独立断言拼图没有被当作本人照片识别。'], 'QUOTE-06': ['失效来源的专门停止路径未完整覆盖。'], 'QUOTE-08': ['未在页面验证合法旧输入保留和修改后再次提交。']}
                row.update(currentStatus='PARTIAL' if cid in gaps else 'PASS', evidence=str(quote_all.relative_to(ROOT)), unassessed=gaps.get(cid, []))
        if cid == 'OWN-06' and (OUT / 'own06/independent-vision.json').exists():
            row.update(currentStatus='PARTIAL', evidence=str((OUT / 'own06/independent-vision.json').relative_to(ROOT)),
                       unassessed=['单张合成图视觉模型及对照已执行；跨照片和重复生成稳定性仍未建立。'])
        if cid == 'TRYON-02':
            mixed = OUT / 'mixed-tryon-generated-20261101-fixed2'
            if (mixed/'report.json').exists() and (mixed/'visual-review.json').exists():
                mr=read(mixed/'report.json'); vr=read(mixed/'visual-review.json')
                if mr.get('passed') is True and all(vr.get('checks', {}).get(k) is True for k in ('retained_top_white_short_sleeve_and_plain','result_has_dark_jeans','identity_and_pose_visually_consistent')):
                    row.update(currentStatus='PASS', evidence=str((mixed/'report.json').relative_to(ROOT)), runtimeJarSha256=vr.get('runtimeJarSha256'),
                               unassessed=['单张合成图片及一次人工式目视，不能代表所有光照和款式。'])
        if cid == 'TRYON-01' and row['currentStatus']=='NOT_RUN_AS_REVIEWED_CASE':
            related=OUT.parent/'storefront-evaluation-continuation-20261031/20261101-182404-4e964b/results.json'
            if related.exists():
                prior=read(related)
                if any(v.get('caseId')=='TRYON-06' and v.get('status')=='PASS' for v in prior.get('cases',[])):
                    row.update(currentStatus='PARTIAL',evidence=str(related.relative_to(ROOT)),
                               runtimeJarSha256=prior.get('runtime',{}).get('JarSha256'),
                               unassessed=['整套选款、拼图、试穿和原消息归属已真实测试；先选单件再选互补单件的完整路径未逐项复跑。'])
        reconciliation=OUT / 'tryon03-unknown-reconciliation.json'
        if cid == 'TRYON-03' and row['currentStatus'] != 'PASS' and reconciliation.exists() and read(reconciliation).get('reconciledStatus')=='PARTIAL':
            row.update(currentStatus='PARTIAL',evidence=str(reconciliation.relative_to(ROOT)),
                       unassessed=['供应商回执UNKNOWN；保留旧观察器超时失败原记录，不重复提交。'])
        if cid == 'QUOTE-07' and quote_cases.get('two-pants-choice',{}).get('passed') is True:
            row.update(currentStatus='PASS', evidence=str(quote_path.relative_to(ROOT)),
                       runtimeJarSha256=quote_report.get('runtime',{}).get('JarSha256'))
        if row['currentStatus']=='NOT_RUN_AS_REVIEWED_CASE' and cid in matrix_support:
            names=matrix_support[cid]
            if all(matrix.get(name,{}).get('passed') is True for name in names):
                row.update(currentStatus='PARTIAL', evidence=str(matrix_path.relative_to(ROOT)),
                           unassessed=['关联矩阵脚本通过；尚未逐项覆盖本用例全部独立验收断言。'])
        if row['currentStatus']=='NOT_RUN_AS_REVIEWED_CASE' and cid in auxiliary_support:
            filename,case_name=auxiliary_support[cid]; path=OUT/filename
            if path.exists() and any(c.get('name')==case_name and c.get('passed') is True for c in read(path).get('cases',[])):
                row.update(currentStatus='PARTIAL',evidence=str(path.relative_to(ROOT)),
                           unassessed=['相关隔离链路已通过，但并非本用例全部原始断言。'])
        if row['currentStatus']=='NOT_RUN_AS_REVIEWED_CASE' and cid=='ENTRY-04':
            idle=OUT/'idle-new-report.json'
            if idle.exists() and read(idle).get('checks',{}).get('actual_idle_expiration_revokes_and_never_revives',{}).get('pass') is True:
                row.update(currentStatus='PARTIAL',evidence=str(idle.relative_to(ROOT)),
                           unassessed=['隔离账号过期和旧页面隔离已验证；旧任务及转写全链路尚未逐项检查。'])
        rows.append(row)
    report = {'createdAt': datetime.now(timezone.utc).isoformat(), 'caseCount': len(rows),
              'userDeferred': ['语音专项（VOICE-*）', 'SEARCH-07：真实无货与资料不足的独立核实',
                               'COLOR-07：辅色点缀面积精确筛选（其他澄清能力不受影响）'],
              'currentCounts': dict(Counter(r['currentStatus'] for r in rows)), 'cases': rows,
              'limitations': ['Earlier run status is historical, not a fresh pass.',
                              'Other matrix and isolated tests are supporting evidence, not automatic full-case passes.',
                              'Visual, supplier and fault-injection gaps remain separately assessed.']}
    OUT.mkdir(parents=True, exist_ok=True)
    (OUT / 'case-ledger.json').write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
    lines = ['# 门店评测用例台账', '', '历史结果与本轮结果分开。未在本轮逐项复跑的用例不自动标为通过；不同运行版本不合并为同版通过率。', '',
             '用户本轮暂缓：语音专项、真实无货与资料不足的独立核实、辅色点缀面积精确筛选；暂缓不等于通过。', '',
             '| 用例 | 内容 | 10月31日结果 | 本轮逐项结果 | 本轮版本前12位 |', '|---|---|---|---|---|']
    lines += [f"| {r['caseId']} | {r['title'].replace('|', '/')} | {r['historicalStatus']} | {r['currentStatus']} | {(r.get('runtimeJarSha256') or '')[:12]} |" for r in rows]
    (OUT / 'case-ledger.md').write_text('\n'.join(lines)+'\n', encoding='utf-8')
    print(json.dumps({'count':len(rows),'currentCounts':report['currentCounts']},ensure_ascii=False))


if __name__ == '__main__':
    main()
