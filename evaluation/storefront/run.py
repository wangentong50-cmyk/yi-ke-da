"""Approved, isolated real-HTTP evaluation of the existing storefront Agent.

This is a runner, not another business Agent. No production filters are used as
the judging oracle. Catalog attributes are frozen before execution; they are
catalog-contract truth, NOT independently verified physical garment colors.
Run from the repo: python evaluation/storefront/run.py --approval FILE
"""
from __future__ import annotations
import argparse
import concurrent.futures
import hashlib
import html
import importlib.util
import json
import pathlib
import re
import secrets
import shutil
import subprocess
import time
import uuid
from collections import Counter
from datetime import datetime, timezone

ROOT = pathlib.Path(__file__).resolve().parents[2]
SPEC = ROOT / 'docs/evaluation/storefront-cases-20261031'
# Explicit grader rubric, independent of the production color matcher. Changes
# to this table change the runner hash recorded with every run.
FAMILIES = {
    'BURGUNDY': 'RED', 'DARK_RED': 'RED', 'BRICK_RED': 'RED', 'WINE_RED': 'RED',
    'LIGHT_RED': 'RED', 'PALE_RED': 'RED', 'ROSE_RED': 'RED', 'BRIGHT_RED': 'RED',
    'LIGHT_BLUE': 'BLUE', 'DARK_BLUE': 'BLUE', 'NAVY': 'BLUE', 'ROYAL_BLUE': 'BLUE',
    'INDIGO': 'BLUE', 'DENIM_BLUE': 'BLUE', 'BLUE_GRAY': 'BLUE', 'SKY_BLUE': 'BLUE', 'COBALT_BLUE': 'BLUE', 'TEAL_BLUE': 'BLUE',
    'LIGHT_GRAY': 'GRAY', 'DARK_GRAY': 'GRAY', 'CHARCOAL': 'GRAY',
    'LIGHT_BROWN': 'BROWN', 'DARK_BROWN': 'BROWN', 'CAMEL': 'BROWN', 'COFFEE': 'BROWN',
}
COLOR_ALIASES = {'DARK_BLUE': 'NAVY', 'NAVY_BLUE': 'NAVY', 'WINE_RED': 'BURGUNDY', 'MAROON': 'BURGUNDY', 'OFF_WHITE': 'IVORY'}
FIXTURE_CONFIRMATION_COLORS = {'SYNTH-01': {'TOP': 'MULTICOLOR', 'BOTTOM': 'OLIVE'}, 'SYNTH-02': {'TOP': 'IVORY', 'BOTTOM': 'BLUE'}}
FIXTURE_REVIEWED_LABELS = {'SYNTH-01': ('黑白横条纹短袖T恤', '橄榄绿全长工装裤'), 'SYNTH-02': ('米白色短袖Polo衫', '蓝色全长牛仔裤')}


def same_color(a, b):
    return COLOR_ALIASES.get(a, a) == COLOR_ALIASES.get(b, b)


def module(name, file):
    spec = importlib.util.spec_from_file_location(name, ROOT / 'scripts' / file)
    value = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(value)
    return value


live = module('eval_http', 'test-search-contract-live-matrix.py')


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def dump(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_suffix(path.suffix + '.tmp')
    temporary.write_text(json.dumps(value, ensure_ascii=False, indent=2, default=str), encoding='utf-8')
    temporary.replace(path)


def sanitize(value):
    """Keep test-owned evidence; never export credentials or signed media URLs."""
    if isinstance(value, dict):
        return {k: sanitize(v) for k, v in value.items()
                if not any(s in k.lower() for s in ('url', 'token', 'cookie', 'csrf', 'password', 'authorization'))}
    if isinstance(value, list):
        return [sanitize(v) for v in value]
    if isinstance(value, str):
        return re.sub(r'https?://[^\s<>"\u0027]+', '[URL_REMOVED]', value)
    return value


def validate_approval(path):
    approval = json.loads(path.read_text(encoding='utf-8-sig'))
    manifest = json.loads((SPEC / 'review-report-manifest.json').read_text(encoding='utf-8'))
    for key in ('reportId', 'caseSetSha256', 'photoManifestSha256'):
        if approval.get(key) != manifest.get(key):
            raise ValueError('Approval version mismatch: ' + key)
    if sha(SPEC / 'cases.json') != approval['caseSetSha256'] or sha(SPEC / 'photo-provenance.json') != approval['photoManifestSha256']:
        raise ValueError('Approved case/photo source changed')
    if approval.get('reviewStatus') != 'CONFIRMED_SELECTED_SCOPE' or not approval.get('review', {}).get('confirmed'):
        raise ValueError('Review is not confirmed')
    ids = approval.get('approvedCaseIds', [])
    known = {c['caseId'] for c in json.loads((SPEC / 'cases.json').read_text(encoding='utf-8'))['cases']}
    if not ids or len(ids) != len(set(ids)) or not set(ids) <= known:
        raise ValueError('Invalid approved IDs')
    if set(ids) & set(approval.get('excludedCaseIds', [])):
        raise ValueError('Conflicting approved/excluded IDs')
    for case_id in ids:
        if approval['review'].get('cases', {}).get(case_id, {}).get('decision') != 'APPROVED':
            raise ValueError('Case selection and review disagree: ' + case_id)
    return approval


def freeze_catalog():
    with live.fixtures.database_module.database() as db, db.cursor() as c:
        c.execute('START TRANSACTION READ ONLY')
        c.execute('''SELECT g.id,g.item_index,g.category_code,g.sub_category_code,g.color_primary,
          g.color_secondary_json,g.accent_colors_json,g.length_code,g.fit_code,g.pattern_code,g.material_tags_json,g.style_tags_json,g.season_tags_json,
          g.cutout_status,g.cutout_sha256,g.attributes_json,l.reference_code,l.reference_status
          FROM fashion_reference_garments g JOIN fashion_reference_looks l ON l.id=g.reference_look_id
          WHERE l.reference_status='ACTIVE' ORDER BY g.id''')
        rows = c.fetchall()
        c.execute('SELECT revision FROM fashion_color_palette_state WHERE id=1')
        revision = c.fetchone()
        c.execute('SELECT version FROM flyway_schema_history WHERE success=1 ORDER BY installed_rank DESC LIMIT 1')
        schema = c.fetchone()
        db.rollback()
    return {'truthLevel': 'FROZEN_CATALOG_ANNOTATIONS_NOT_PHYSICAL_COLOR_GOLD',
            'rows': rows, 'palette': revision, 'schema': schema}


def catalog_index(catalog):
    return {'DATASET-' + r['reference_code'] + '-' + str(r['item_index']): r for r in catalog['rows']}


def assertion(name, condition, actual=None):
    return {'name': name, 'status': 'PASS' if condition else 'FAIL', 'actual': actual}


def query_from(events):
    values = [e['details'].get('query') for e in events
              if e['kind'] in ('SEARCH_SHEET_APPLIED', 'GUIDE_CONSTRAINTS') and isinstance(e['details'].get('query'), dict)]
    return values[-1] if values else None


def grade_items(response, index, *, category=None, length=None, colors=None, jeans=False, coverage=False, independently_eligible_count=None):
    images = live.h.attachments(response)
    checks = [assertion('返回可选商品（HTTP 200不作为业务成功）', bool(images), len(images))]
    if not images:
        if independently_eligible_count is None:
            checks[0] = {'name': '未返回商品；待独立可满足性判定', 'status': 'UNASSESSED', 'actual': '不能仅凭粗粒度目录颜色或业务拒绝理由认定有货/无货'}
        return checks, []
    rows = [index.get(a.get('selectionAction', {}).get('candidateId', '')) for a in images]
    checks.append(assertion('每个结果都能追溯到冻结目录', all(r is not None for r in rows)))
    checks.append(assertion('每件商品都有选择句柄且顺序正确', all(
        a.get('selectionAction') and a.get('selectionRank') == n + 1 for n, a in enumerate(images))))
    products = [r for r in rows if r]
    if category:
        checks.append(assertion('目标品类正确', len(products) == len(images) and all(r['category_code'] == category for r in products), [r['category_code'] for r in products]))
    if length:
        checks.append(assertion('全部为要求的长度', len(products) == len(images) and all(r['length_code'] == length for r in products), [r['length_code'] for r in products]))
    if jeans:
        checks.append(assertion('全部为牛仔裤，不以短裤凑数', len(products) == len(images) and all(
            r['sub_category_code'] == 'JEANS' for r in products), [r['sub_category_code'] for r in products]))
    if colors:
        observed = {FAMILIES.get(r['color_primary'], r['color_primary']) for r in products}
        checks.append(assertion('主色满足允许范围', len(products) == len(images) and observed <= set(colors), sorted(observed)))
        if coverage:
            checks.append(assertion('输出同时覆盖两个主色分支', set(colors) <= observed, sorted(observed)))
    return checks, products


TEXT = {
    'SEARCH-02': ['找蓝色牛仔长裤，不要短裤。'],
    'SEARCH-03': ['找灰色或者棕色的裤子。', '我只要长裤。'],
    'COLOR-01': ['找靛蓝色上衣，没有准确色可以近色替代。'],
    'COLOR-02': ['找淡红色上衣。'],
    'COLOR-03': ['找薄荷绿上衣。'],
    'COLOR-04': ['红色或者蓝色上衣，两种都给我看看。'],
    'STATE-03': ['换一批灰色或棕色裤子。', '只要长裤。', '允许看过的款式，但必须是灰色或者棕色长裤。'],
    'STATE-04': ['找灰色或棕色长裤。', '颜色不限，仍要长裤。'],
    'STATE-08': ['先要灰色或棕色裤子。', '明确改为灰色或者黑色长裤。', '允许看过的款式，但必须是灰色或者黑色长裤。'],
    'OUTFIT-01': ['薄荷绿上衣搭配牛仔裤。'],
    'OUTFIT-02': ['白色上衣配深色长裤，给两套。'],
    'OUTFIT-04': ['给我四套穿搭。'],
}

BLOCKED = {
    'RECOVERY-03': '需要可控地注入缺失工具集；自然成功请求不能证明重规划能力，当前不在业务运行时加测试后门。',
    'RECOVERY-04': '需要确定性语义故障注入及有界重试观测；不能用正常请求冒充故障恢复。',
    'VOICE-01': '尚缺经审核的原始音频与逐字转写；文字清理测试不能替代真实录音/停顿/识别链路。',
    'UI-01': '已有浏览器测试可复用，但该六步完整用例尚未建立同一次轨迹的独立适配器。',
    'OWN-06': '需要确认标签注入、付费生成以及独立外观判分；原图哈希不能证明生成图未改色。',
}


def read_options(client):
    with live.fixtures.database_module.database() as db, db.cursor() as c:
        c.execute('START TRANSACTION READ ONLY')
        c.execute('''SELECT options_json FROM fashion_external_outfit_pages
          WHERE scoped_user_id=(SELECT scoped_user_id FROM storefront_journeys WHERE id=%s)
          ORDER BY created_at DESC LIMIT 1''', (client.journey,))
        row = c.fetchone()
        db.rollback()
    return json.loads(row['options_json']) if row else None


def observe(client, text):
    rid, response, elapsed = live.send(client, text)
    events = collect_decisions(client, rid)
    return {'requestId': rid, 'input': text, 'seconds': elapsed,
            'response': sanitize(response), 'events': sanitize(events)}, response, events


def collect_decisions(client, request_id):
    # COMPLETE is committed before the worker's finally block appends its cost
    # receipt. Wait for bounded observation completion, never rerun the request.
    until = time.monotonic() + 2
    while True:
        events = live.audit(client, request_id)
        if not request_id or any(e['kind'] == 'EXECUTION_COST' for e in events) or time.monotonic() >= until:
            return events
        time.sleep(.05)


def quality_checks(events):
    costs = [e['details'] for e in events if e['kind'] == 'EXECUTION_COST']
    if not costs:
        return [{'name': '本轮纠错与重规划未超上限', 'status': 'UNASSESSED', 'actual': '缺EXECUTION_COST观测，不能判定预算符合或违反'}]
    return [assertion('本轮纠错与重规划未超上限', bool(costs) and all(
        v.get('corrections', 999) <= 3 and v.get('replans', 999) <= 1 for v in costs), costs)]


def evaluate_text(case_id, client, index, row=None):
    row = row if row is not None else {'caseId': case_id, 'steps': [], 'checks': [], 'unassessed': []}
    for n, text in enumerate(TEXT[case_id]):
        step, response, events = observe(client, text)
        row['steps'].append(step)
        row['checks'] += quality_checks(events)
        if n != len(TEXT[case_id]) - 1:
            continue
        if case_id.startswith('OUTFIT'):
            images = live.h.attachments(response)
            row['checks'] += [assertion('返回搭配且每套均可选择', bool(images) and all(a.get('selectionAction') and a.get('selectionRank', 0) > 0 for a in images), len(images))]
            options = read_options(client)
            row['options'] = sanitize(options)
            row['checks'].append(assertion('每张搭配图有对应原件清单', isinstance(options, list) and len(options) == len(images) and bool(options)))
            for option in options or []:
                garments = option.get('garments', [])
                parts = {g.get('role'): index.get(g.get('candidateCode')) for g in garments}
                complete = bool(parts.get('TOP')) and bool(parts.get('BOTTOM'))
                row['checks'].append(assertion('每套TOP/BOTTOM均能映射冻结商品', complete))
                if not complete:
                    continue
                top, bottom = parts['TOP'], parts['BOTTOM']
                row['checks'].append(assertion('每套部位分类正确', top['category_code'] == 'TOP' and bottom['category_code'] == 'BOTTOM'))
                if case_id == 'OUTFIT-01':
                    row['checks'].append(assertion('每套下装都是牛仔裤', bottom['sub_category_code'] == 'JEANS', bottom['sub_category_code']))
                if case_id == 'OUTFIT-02':
                    row['checks'] += [assertion('每套白色上衣', top['color_primary'] in ('WHITE', 'IVORY', 'OFF_WHITE'), top['color_primary']),
                                      assertion('每套深色长裤', bottom['color_primary'] in ('BLACK', 'CHARCOAL', 'NAVY', 'DARK_BLUE', 'DARK_BROWN', 'DARK_GRAY') and bottom['length_code'] == 'FULL_LENGTH', {'color': bottom['color_primary'], 'length': bottom['length_code']})]
            if case_id == 'OUTFIT-01':
                row['unassessed'].append('牛仔裤与部位已独立核对；薄荷绿替代级别尚缺审核颜色排序gold。')
            if case_id == 'OUTFIT-02':
                row['checks'].append(assertion('实际返回要求的两套', len(images) == 2, len(images)))
            if case_id == 'OUTFIT-04':
                row['checks'].append(assertion('实际返回四套且rank不串位', len(images) == 4 and [a.get('selectionRank') for a in images] == [1, 2, 3, 4], len(images)))
                if len(images) >= 3:
                    selected = client.wait(client.call('/actions/select', {'action': images[2]['selectionAction']}))
                    row['selectionResponse'] = sanitize(selected)
                    row['checks'].append(assertion('第三套选择被受理', selected.get('accepted') is True))
                    row['unassessed'].append('真实select已执行；最终选中原件快照与第三套的一致性仍需独立查询核对。')
        else:
            kwargs = {'category': 'TOP' if case_id.startswith('COLOR') else 'BOTTOM'}
            if case_id.startswith(('SEARCH', 'STATE')):
                kwargs['length'] = 'FULL_LENGTH'
            if case_id == 'SEARCH-02':
                kwargs['jeans'] = True
                kwargs['colors'] = {'BLUE'}
            if case_id in ('SEARCH-03', 'STATE-03'):
                kwargs['colors'] = {'GRAY', 'BROWN'}
            if case_id == 'STATE-08':
                kwargs['colors'] = {'GRAY', 'BLACK'}
            if case_id == 'COLOR-04':
                kwargs.update(colors={'RED', 'BLUE'}, coverage=True)
            checks, products = grade_items(response, index, **kwargs)
            row['checks'] += checks
            row['products'] = products
            query = query_from(events)
            if kwargs.get('length'):
                row['checks'].append(assertion('执行查询仍保留FULL_LENGTH', query is not None and query.get('shape', {}).get('LENGTH') == 'FULL_LENGTH', query))
            if case_id == 'STATE-04':
                sheets = [e['details'] for e in events if e['kind'] == 'SEARCH_SHEET_APPLIED']
                row['checks'].append(assertion('已清空正向颜色而非保留旧OR', query is not None and not query.get('color') and not query.get('palette') and not any(p.get('attribute') == 'COLOR' for p in query.get('predicates', [])) and bool(sheets) and not any(c.get('operation') == 'INCLUDE' for c in sheets[-1].get('colors', [])), query))
            if case_id in ('STATE-03', 'STATE-08'):
                row['unassessed'].append('本次仅测文本允许已看；尚未点击真实续接按钮、证明旧商品重现。')
            if case_id in ('COLOR-01', 'COLOR-02', 'COLOR-03'):
                matches = [a.get('candidateSnapshot', {}).get('colorMatch', {}) for a in live.h.attachments(response)]
                row['checks'].append(assertion('颜色替代提供实际主色且与目录相符', bool(products) and len(products) == len(matches) and all(same_color(m.get('actualColor'), p['color_primary']) for m, p in zip(matches, products)), matches))
                row['unassessed'].append('已测可检索/可选及实际颜色；完整准确→近色→同系→辅色顺序还缺独立审核色差与排序gold，不记为完整通过。')
    return row


def evaluate_preference(case_id, client, index, row=None):
    row = row if row is not None else {'caseId': case_id, 'steps': [], 'checks': [], 'unassessed': []}
    login, password = 'eval_' + uuid.uuid4().hex[:16], secrets.token_urlsafe(24)
    client.set_session(client.call('/members/register', {'loginName': login, 'password': password, 'displayName': '评测隔离账号'}))
    step, response, events = observe(client, '以后不要给我推荐黑色上衣。')
    row['steps'].append(step)
    prefs = client.call('/preferences')['preferences']
    found = [p for p in prefs if p.get('scopeType') == 'CATEGORY' and p.get('scopeCode') == 'TOP' and p.get('valueCode') == 'BLACK' and p.get('polarity') == 'NEGATIVE']
    row['checks'].append(assertion('长期偏好实际持久写回且限定TOP', len(found) == 1 and len(prefs) == 1, prefs))
    row['checks'].append(assertion('有COMMITTED写回执', any(e['kind'] == 'PREFERENCE_WRITE' and e['details'].get('status') == 'SAVED' and e['details'].get('code') == 'COMMITTED' for e in events)))
    client.close()
    client.csrf = ''
    client.set_session(client.call('/members/login', {'loginName': login, 'password': password}))
    row['checks'].append(assertion('退出重登偏好仍存在', client.call('/preferences')['preferences'] == prefs))
    step, response, events = observe(client, '帮我找几件上衣，按我的个人偏好来。')
    row['steps'].append(step)
    checks, products = grade_items(response, index, category='TOP')
    row['checks'] += checks + [assertion('黑主色上衣被排除，仍返回其他颜色', bool(products) and all(p['color_primary'] not in ('BLACK', 'UNKNOWN', 'BLACK_WHITE') for p in products))]
    filters = [e['details'] for e in events if e['kind'] == 'PREFERENCE_FILTER']
    row['checks'].append(assertion('后端使用主色范围而非副色全覆盖', bool(filters) and all(p.get('negativeColorCoverage') == 'PRIMARY' for p in filters), filters))
    row['checks'] += quality_checks(events)
    if case_id == 'PREF-02':
        row['unassessed'].append('目前仅实测单件路径；整套/本人衣物路径、白主黑图案正向对照尚未执行。')
    return row


def own_rows(sql, params):
    with live.fixtures.database_module.database() as db, db.cursor() as c:
        c.execute('START TRANSACTION READ ONLY')
        c.execute(sql, params)
        result = c.fetchall()
        db.rollback()
    return result


def evaluate_own(case_id, client, index, row):
    fixture = SPEC / 'assets' / ('synthetic-ivory-polo-blue-jeans.png' if case_id == 'OWN-02' else 'synthetic-striped-top-olive-cargo.png')
    consent = client.call('/journeys/' + client.journey + '/photo-consent')
    client.call('/journeys/' + client.journey + '/photo-consent', {'consentVersion': consent['consentVersion'], 'granted': True})
    rid, response, elapsed = live.send(client, text_value='保存这张本人照片供后续搭配使用，不要试穿。', image=fixture, purpose='REPLACE_PERSON')
    row['steps'].append({'requestId': rid, 'input': '[APPROVED_SYNTHETIC_PHOTO_UPLOAD]', 'photoSha256': sha(fixture), 'seconds': elapsed, 'response': sanitize(response), 'events': sanitize(live.audit(client, rid))})
    until, observation = time.monotonic() + 150, None
    while time.monotonic() < until:
        found = own_rows('''SELECT observation_id,status,result_json,source_asset_id,source_asset_version
            FROM storefront_photo_observations WHERE journey_id=%s ORDER BY uploaded_at DESC LIMIT 1''', (client.journey,))
        if found and found[0]['status'] not in ('QUEUED', 'RUNNING'):
            observation = found[0]
            break
        time.sleep(1)
    row['checks'].append(assertion('后台照片识别实际结束', bool(observation), observation.get('status') if observation else None))
    if not observation:
        return row
    row['observation'] = sanitize(observation)
    inventory = json.loads(observation['result_json']) if observation.get('result_json') else {}
    row['checks'].append(assertion('同张原照保留上衣和裤子两个观察', {'TOP', 'BOTTOM'} <= {g.get('category') for g in inventory.get('garments', [])}))
    scenarios = [('TOP', '用我刚上传照片里的上衣搭配非黑色长裤，保留本人上衣，不用试穿。')] if case_id == 'OWN-02' else [('BOTTOM', '保留我刚上传照片里的裤子，给它找浅色上衣，只换上衣，不用试穿。')]
    if case_id == 'OWN-04':
        scenarios.append(('TOP', '改用我这同一张原照片里的上衣，给它找浅蓝色或者白色裤子，不再保留裤子，不用试穿。'))
    for source_role, message in scenarios:
        step, response, events = observe(client, message)
        row['steps'].append(step)
        if not live.h.attachments(response):
            views = client.call('/photo-recognition/current')
            pending = next((v for v in views if v.get('status') == 'NEEDS_CONFIRMATION' and any(g.get('category') == source_role for g in v.get('result', {}).get('garments', []))), None)
            if pending:
                garment = next(g for g in pending['result']['garments'] if g.get('category') == source_role)
                fields = garment.get('evidence', {}).get('confirmationFields', [])
                # Answers are from the user's approved synthetic fixture labels,
                # never guessed from a previous model output.
                if set(fields) <= {'COLOR', 'CATEGORY'}:
                    color = FIXTURE_CONFIRMATION_COLORS['SYNTH-02' if case_id == 'OWN-02' else 'SYNTH-01'][source_role]
                    confirmation = client.call('/photo-recognition/confirm', {'id': pending['id'], 'revision': pending['revision'], 'requestId': str(uuid.uuid4()), 'garmentId': garment['anchorId'], 'mode': 'CONFIRM_FIELDS', 'color': color if 'COLOR' in fields else None, 'category': source_role if 'CATEGORY' in fields else None, 'fit': None, 'pattern': None, 'polygon': []})
                    started = time.monotonic()
                    queued = client.call('/photo-recognition/continue', {'id': confirmation['id'], 'revision': str(confirmation['revision'])})
                    response = client.wait(queued)
                    rid = queued.get('requestId', '')
                    events = live.audit(client, rid)
                    row['steps'].append({'requestId': rid, 'input': '[CONFIRM_APPROVED_LABELS_AND_CONTINUE]', 'confirmedColor': color, 'seconds': round(time.monotonic() - started, 3), 'response': sanitize(response), 'events': sanitize(events)})
                else:
                    row['unassessed'].append('需轮廓/版型人工标注，现有审核照片标签不能自动回答：' + str(fields))
        target = 'BOTTOM' if source_role == 'TOP' else 'TOP'
        checks, products = grade_items(response, index, category=target)
        row['checks'] += checks
        row.setdefault('productsByTurn', []).append(products)
        if case_id == 'OWN-02':
            row['checks'].append(assertion('下装排除黑色主色且保留长裤', bool(products) and all(FAMILIES.get(p['color_primary'], p['color_primary']) != 'BLACK' and p['length_code'] == 'FULL_LENGTH' for p in products)))
        task_rows = own_rows("SELECT JSON_EXTRACT(progress_json,'$.internalGarmentTask') task FROM storefront_web_request WHERE journey_id=%s AND request_id=%s", (client.journey, row['steps'][-1]['requestId']))
        task = json.loads(task_rows[0]['task']) if task_rows and task_rows[0].get('task') else None
        row.setdefault('tasks', []).append(sanitize(task))
        preserved = (task or {}).get('preserved', [])
        row['checks'].append(assertion('固定对象来自原本人照片且部位正确', len(preserved) == 1 and preserved[0].get('scope') == 'TEMPORARY_UPLOAD' and preserved[0].get('role') == source_role and preserved[0].get('origin', {}).get('sourceAssetId') == observation['source_asset_id'], preserved))
        targets = (task or {}).get('conditions', {}).get('garments', [])
        row['checks'].append(assertion('持久任务只检索目标部位', bool(targets) and all(g.get('role') == target for g in targets), targets))
        row['checks'].append(assertion('无明确试穿要求时不提交试穿', not any(e['kind'] in ('QUOTED_TRYON_SUBMITTED', 'TRYON_SUBMITTED') for e in events)))
    row['unassessed'].append('来源、部位和返回商品已检查；浅色/蓝白OR语义与完整视觉准确度尚需逐断言独立判分，不记完整通过。')
    return row


def evaluate_quotes(case_id, client, index, row):
    # Quoted-image composition also requires consent, even for catalog images.
    # Only this isolated test principal is affected.
    consent = client.call('/journeys/' + client.journey + '/photo-consent')
    client.call('/journeys/' + client.journey + '/photo-consent', {'consentVersion': consent['consentVersion'], 'granted': True})
    step, tops, events = observe(client, '独立找几件蓝色上衣，先看商品，不搭整套、不试穿。')
    row['steps'].append(step)
    top_request = step['requestId']
    step, bottoms, events = observe(client, '换个任务，独立找几条灰色长裤，先看商品，不搭整套、不试穿。')
    row['steps'].append(step)
    bottom_request = step['requestId']
    top_images, bottom_images = live.h.attachments(tops), live.h.attachments(bottoms)
    if len(top_images) < 2 or len(bottom_images) < 2:
        row['checks'].append(assertion('引用准备阶段至少有两件上衣和两条裤子', False))
        return row
    selector = lambda r, n: {'requestId': r, 'role': 'assistant', 'index': n, 'eventId': 0}
    if case_id == 'QUOTE-03':
        quotes = [selector(top_request, 0), selector(bottom_request, 0), selector(top_request, 1), selector(bottom_request, 1)]
        message = '这4张只是供我指定选择。仅保留图1中的上衣和图4中的裤子，组合一套搭配拼图，不使用图2和图3，不试穿，不生成新衣物。'
        expected = {top_images[0]['selectionAction']['candidateId'], bottom_images[1]['selectionAction']['candidateId']}
    else:
        quotes = [selector(bottom_request, 0), selector(bottom_request, 1)]
        message = '把这一套穿到我身上。'
        expected = None
    for quote in quotes:
        client.call('/image-quotes/prepare', quote)
    boundary = 'Evaluation' + uuid.uuid4().hex
    data = b''.join(f'--{boundary}\r\nContent-Disposition: form-data; name="{key}"\r\n\r\n{value}\r\n'.encode() for key, value in {'text': message, 'imageQuotes': json.dumps(quotes)}.items()) + f'--{boundary}--\r\n'.encode()
    started = time.monotonic()
    queued = client.call('/messages', data, content_type='multipart/form-data; boundary=' + boundary)
    response = client.wait(queued)
    rid = queued.get('requestId', '')
    events = live.audit(client, rid)
    row['steps'].append({'requestId': rid, 'input': message, 'quotes': quotes, 'seconds': round(time.monotonic() - started, 3), 'response': sanitize(response), 'events': sanitize(events)})
    row['checks'].append(assertion('未替顾客选择或提交付费试穿', not any(e['kind'] == 'QUOTED_TRYON_SUBMITTED' for e in events)))
    if expected:
        composed = [e['details'] for e in events if e['kind'] == 'QUOTED_OUTFIT_COMPOSED']
        actual = composed[-1].get('garments', []) if composed else []
        row['checks'].append(assertion('组合实际使用图1上衣和图4裤子', bool(actual) and {g.get('candidateCode') for g in actual} == expected and {g.get('role') for g in actual} == {'TOP', 'BOTTOM'}, actual))
        row['checks'].append(assertion('组合结果有图可查看', bool(live.h.attachments(response))))
        payload = own_rows('SELECT payload_json FROM storefront_web_request WHERE journey_id=%s AND request_id=%s', (client.journey, rid))
        stored = json.loads(payload[0]['payload_json']).get('quotes', []) if payload else []
        row['checks'].append(assertion('四引用全部持久保存且顺序不变', len(stored) == 4, sanitize(stored)))
        timeline = client.call('/timeline')
        turns = [t for t in timeline if t.get('requestId') == rid and t.get('role') == 'user']
        row['checks'].append(assertion('用户历史消息仍显示四引用', bool(turns) and len(turns[-1].get('quotes', [])) == 4))
        row['unassessed'].append('组合原件和四引用数量已验证；实际持久化selector顺序与输出图片像素可读性尚需进一步核对。')
    else:
        row['checks'].append(assertion('有歧义时没有任取一条裤子出图', not live.h.attachments(response)))
        offered = live.actions(response)
        row['checks'].append(assertion('返回可选择的澄清选项', len(offered) >= 2, offered))
        row['unassessed'].append('需把澄清按钮对应到两条真实裤子身份；未因此宣称澄清内容完全正确。')
    return row


def status(row):
    if any(c['status'] == 'FAIL' for c in row.get('checks', [])):
        return 'FAIL'
    if row.get('unassessed') or any(c['status'] == 'UNASSESSED' for c in row.get('checks', [])):
        return 'PARTIAL'
    return 'PASS' if row.get('checks') else 'BLOCKED_ADAPTER'


def run_case(case_id, index, out):
    start = time.monotonic()
    row = {'caseId': case_id, 'steps': [], 'checks': [], 'unassessed': []}
    if case_id not in TEXT and not case_id.startswith('PREF') and case_id not in ('OWN-02', 'OWN-03', 'OWN-04', 'QUOTE-03', 'QUOTE-07'):
        row.update(status='BLOCKED_ADAPTER', reason=BLOCKED.get(case_id, '已批准但尚缺完整执行/判分适配器；不把历史测试当成本次成绩。'))
        dump(out / 'cases' / (case_id + '.json'), row)
        return row
    try:
        with live.fixtures.test_device() as token:
            client = live.h.Client(token)
            try:
                client.start()
                row['journeyId'] = client.journey
                if case_id.startswith('PREF'):
                    row = evaluate_preference(case_id, client, index, row)
                elif case_id.startswith('OWN'):
                    row = evaluate_own(case_id, client, index, row)
                elif case_id.startswith('QUOTE'):
                    row = evaluate_quotes(case_id, client, index, row)
                else:
                    row = evaluate_text(case_id, client, index, row)
            finally:
                try:
                    client.close()
                except Exception:
                    pass
        row['status'] = status(row)
    except Exception as error:
        # A transport/adapter exception never gets promoted to business PASS.
        row.update(status='ERROR_EXECUTION', error=sanitize(str(error))[:2000])
    row['seconds'] = round(time.monotonic() - start, 3)
    dump(out / 'cases' / (case_id + '.json'), sanitize(row))
    print(case_id + ': ' + row['status'], flush=True)
    return row


def write_report(out, report):
    dump(out / 'results.json', report)
    labels = {'PASS': '完整通过', 'FAIL': '发现问题', 'PARTIAL': '部分完成', 'BLOCKED_ADAPTER': '尚未接入', 'ERROR_EXECUTION': '执行异常'}
    specs = {c['caseId']: c['steps'][0]['description'] for c in json.loads((SPEC / 'cases.json').read_text(encoding='utf-8'))['cases']}
    rows = []
    for row in report['cases']:
        failures = [c['name'] for c in row.get('checks', []) if c['status'] == 'FAIL']
        notes = failures + row.get('unassessed', []) + ([row.get('error') or row.get('reason')] if row.get('error') or row.get('reason') else [])
        rows.append('<tr><td>' + html.escape(row['caseId']) + '<br><small>' + html.escape(specs.get(row['caseId'], '')) + '</small></td><td>' + html.escape(labels.get(row['status'], row['status'])) + '</td><td>' + str(row.get('seconds', '—')) + '</td><td>' + '<br>'.join(html.escape(str(n)) for n in notes) + '</td></tr>')
    page = '''<!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>门店 Agent 首轮评测</title><style>body{font:16px/1.6 system-ui;max-width:1160px;margin:40px auto;padding:0 20px;color:#292622}table{border-collapse:collapse;width:100%}td,th{padding:12px;text-align:left;border-bottom:1px solid #ddd;vertical-align:top}th{background:#f4f1eb}code{background:#eee;padding:3px}h1{font-size:28px}</style><h1>门店 Agent 真实评测</h1>'''
    page += '<p>这是调用现有门店 Agent 的独立评测脚本，不是重新做一个业务 Agent。脚本发请求、收集工具与状态证据、核对商品和来源，再生成结果。</p>'
    page += '<p>运行：' + html.escape(report['runId']) + '</p><p><strong>' + ' · '.join(html.escape(labels.get(k, k)) + ' ' + str(v) for k, v in report['counts'].items()) + '</strong></p>'
    if report.get('coverage'):
        c = report['coverage']
        page += f'<p>已批准 {c["approved"]} 类场景，本轮实际执行 {c["executedCases"]} 类、{c["businessSteps"]} 个业务步骤（包含测试器修正前的尝试）。部分完成表示已有证据通过，但还缺完整判分；不等于业务失败。</p>'
    if report.get('gradingRevisions'):
        page += '<p>评分修订（不重发业务请求）：' + '<br>'.join(html.escape(v['reason']) for v in report['gradingRevisions']) + '</p>'
    if report.get('latency'):
        page += '<p>混合步骤延迟基线：' + html.escape(json.dumps(report['latency'], ensure_ascii=False)) + '</p>'
    if report.get('auxiliaryTests'):
        page += '<p>辅助测试（与真实Agent成绩分开）：' + html.escape(json.dumps(report['auxiliaryTests'], ensure_ascii=False)) + '</p>'
    if report.get('executionIssues'):
        page += '<details><summary>评测执行器问题与原始尝试（均保留记录）</summary><ul>' + ''.join('<li>' + html.escape(v['caseId'] + '：' + v['message']) + '</li>' for v in report['executionIssues']) + '</ul></details>'
    page += '<p>PASS仅代表本次完整适配且已验证的用例。PARTIAL为部分检查通过、仍有未测断言；BLOCKED不计通过。未执行其余未批准48项。商品属性以冻结目录为准，不能据此宣称实物颜色或生成外观准确。</p>'
    page += '<p>每批每例执行一次。修正评测器后复测会保留之前尝试，不自动重跑刷分。费用：未知（供应商未返回完整用量/账单），不能记作0元。延迟含模型、工具及服务端处理，不等于首字延迟。原始证据留在本地对应cases目录。</p>'
    page += '<style>p,td,small{overflow-wrap:anywhere}.table-wrap{overflow-x:auto}table{min-width:720px}</style><div class="table-wrap"><table><tr><th>用例</th><th>状态</th><th>秒</th><th>失败或尚未覆盖</th></tr>' + ''.join(rows) + '</table></div></html>'
    (out / 'report.html').write_text(page, encoding='utf-8')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--approval', type=pathlib.Path, required=True)
    parser.add_argument('--out', type=pathlib.Path)
    parser.add_argument('--workers', type=int, default=2, choices=(1, 2))
    parser.add_argument('--cases', nargs='+', help='Execute only this approved subset; never adds unapproved cases')
    args = parser.parse_args()
    approval = validate_approval(args.approval)
    manifest = json.loads((SPEC / 'review-report-manifest.json').read_text(encoding='utf-8'))
    for photo in manifest['photos']:
        reviewed = approval['review'].get('photos', {}).get(photo['id'], {})
        if not reviewed.get('approved') or sha(SPEC / photo['file']) != photo['sha256']:
            raise ValueError('Synthetic photo is not approved or has changed: ' + photo['id'])
        if (reviewed.get('top'), reviewed.get('bottom')) != FIXTURE_REVIEWED_LABELS.get(photo['id']):
            raise ValueError('Reviewed photo labels changed; update the fixture answer adapter before execution: ' + photo['id'])
    selected = args.cases or approval['approvedCaseIds']
    if not set(selected) <= set(approval['approvedCaseIds']) or len(selected) != len(set(selected)):
        parser.error('--cases must be a unique approved subset')
    run_id = datetime.now().strftime('%Y%m%d-%H%M%S') + '-' + uuid.uuid4().hex[:6]
    out = args.out or ROOT / 'target/storefront-evaluation-runs' / run_id
    out.mkdir(parents=True, exist_ok=False)
    dump(out / 'approval.json', approval)
    shutil.copyfile(__file__, out / 'runner-source.py')
    catalog = freeze_catalog()
    dump(out / 'catalog.json', catalog)
    metadata = ROOT / 'target/runtime/preview-8092.metadata.json'
    report = {'schemaVersion': 'storefront-live-evaluation-v1', 'runId': run_id,
              'startedAt': datetime.now(timezone.utc).isoformat(), 'scope': 'CURRENT_STOREFRONT_ONLY',
              'approvalSha256': sha(args.approval), 'reportId': approval['reportId'],
              'gitHead': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip(),
              'runtime': json.loads(metadata.read_text('utf-8-sig')) if metadata.exists() else None,
              'runnerSha256': sha(pathlib.Path(__file__)), 'catalogSha256': sha(out / 'catalog.json'),
              'catalogSize': len(catalog['rows']), 'cost': {'status': 'UNKNOWN_NOT_ZERO'},
              'attemptsPerCase': 1, 'newBusinessAgentCreated': False, 'cases': [], 'counts': {}}
    report['approvedCaseIds'] = approval['approvedCaseIds']
    report['selectedCaseIds'] = selected
    print('RUN ' + str(out), flush=True)
    index = catalog_index(catalog)
    with concurrent.futures.ThreadPoolExecutor(max_workers=args.workers) as pool:
        futures = {pool.submit(run_case, case_id, index, out): case_id for case_id in selected}
        for future in concurrent.futures.as_completed(futures):
            report['cases'].append(future.result())
            report['cases'].sort(key=lambda c: approval['approvedCaseIds'].index(c['caseId']))
            report['counts'] = dict(Counter(c['status'] for c in report['cases']))
            write_report(out, report)
    report['finishedAt'] = datetime.now(timezone.utc).isoformat()
    write_report(out, report)
    print(json.dumps(report['counts'], ensure_ascii=False), flush=True)
    print('REPORT ' + str(out / 'report.html'), flush=True)


if __name__ == '__main__':
    main()
