"""Four isolated real HTTP scenarios; assert vectors and knowledge separately."""
import importlib.util
import json
import pathlib
import time
import uuid

ROOT = pathlib.Path(__file__).resolve().parents[1]
COLLECTION = 'ykd_fashion_wardrobe_shadow_20261007_manifest_v1'
OUT = ROOT/'target/vector-repair-storefront.json'

def module(name, file):
    spec = importlib.util.spec_from_file_location(name, ROOT/'scripts'/file)
    value = importlib.util.module_from_spec(spec); spec.loader.exec_module(value)
    return value

h = module('vector_http', 'test-storefront-feedback.py')
f = module('vector_fixture', 'showcase-test-fixtures.py')
report = {'checks': {}, 'journeys': [], 'collection': COLLECTION}

def save():
    OUT.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')

def text(c, value):
    boundary = 'Vector' + uuid.uuid4().hex
    body = (f'--{boundary}\r\nContent-Disposition: form-data; name="text"\r\n\r\n{value}\r\n--{boundary}--\r\n').encode()
    return c.wait(c.call('/messages', body, content_type='multipart/form-data; boundary='+boundary))

def evidence(c, reply, target, name, anchor=None, exclude=None, expected_count=6):
    codes = h.codes(reply)
    assert 1 <= len(codes) <= 6 and len(set(codes)) == len(codes), reply
    if expected_count is not None: assert len(codes) == expected_count, reply
    assert not set(codes).intersection(exclude or []), codes
    with f.database_module.database() as db, db.cursor() as cur:
        cur.execute('SELECT state_json FROM fashion_visual_guide_state WHERE journey_id=%s', (c.journey,))
        state = json.loads(cur.fetchone()['state_json'])
        if anchor: assert state['anchorCode'] == anchor, state
        cur.execute("SELECT g.category_code FROM fashion_reference_garments g JOIN fashion_reference_looks l ON l.id=g.reference_look_id WHERE CONCAT('DATASET-',l.reference_code,'-',g.item_index) IN ("+','.join(['%s']*len(codes))+')', codes)
        rows = cur.fetchall()
        assert len(rows) == len(codes) and all(r['category_code'] == target for r in rows), rows
        cur.execute("SELECT request_id,snapshot_json FROM fashion_recommendation_decisions WHERE journey_id=%s AND decision_kind='VECTOR_RETRIEVAL' ORDER BY created_at DESC LIMIT 1", (c.journey,))
        row = cur.fetchone(); assert row, 'Vector diagnostic absent'
        vector = json.loads(row['snapshot_json']); d = vector['diagnostics']
        assert vector['semanticAvailable'] and vector['effectiveHits'] > 0, vector
        assert d['collection'] == COLLECTION and d['execution'] == 'LIVE_VECTOR', d
        assert d['returnedDocuments'] > 0 and d['versionAccepted'] > 0 and d['provenanceRejected'] == 0, d
        request = row['request_id']
        cur.execute("SELECT decision_kind,snapshot_json FROM fashion_recommendation_decisions WHERE journey_id=%s AND request_id=%s AND decision_kind IN ('RETRIEVAL','KNOWLEDGE_RETRIEVAL')", (c.journey, request))
        facts = {r['decision_kind']: json.loads(r['snapshot_json']) for r in cur.fetchall()}
        assert facts['RETRIEVAL']['semanticHits'] > 0, facts
        kb = facts['KNOWLEDGE_RETRIEVAL']
        assert kb['status'] in {'RETRIEVED','CACHE_HIT'} and kb['evidence'], kb
        projected = c.call('/journey-insights')['decisions']
        assert any(r['kind'] == 'VECTOR_RETRIEVAL' for r in projected), projected
    report['checks'][name] = {'pass': True, 'requestId': request, 'count': len(codes),
        'codes': codes, 'target': target, 'anchor': state.get('anchorCode'),
        'vector': vector, 'retrieval': {k:v for k,v in facts['RETRIEVAL'].items() if k not in {'candidates','preferences'}},
        'knowledgeSource': kb['source'], 'knowledgeRules': [e['ruleId'] for e in kb['evidence']]}
    save(); print(name+'=PASS', flush=True)
    return state

def upload(c):
    consent = c.call('/journeys/'+c.journey+'/photo-consent')
    c.call('/journeys/'+c.journey+'/photo-consent', {'consentVersion': consent['consentVersion'], 'granted': True})
    image = pathlib.Path(r'D:\小红书\wet\纯净数据_20260801\原始套装图\017_无业游男_灰色针织Polo米白工装裤.webp')
    boundary = 'VectorPhoto'+uuid.uuid4().hex
    data = (f'--{boundary}\r\nContent-Disposition: form-data; name="images"; filename="public-person.webp"\r\nContent-Type: image/webp\r\n\r\n').encode()+image.read_bytes()+f'\r\n--{boundary}--\r\n'.encode()
    draft = c.call('/photo-drafts', data, content_type='multipart/form-data; boundary='+boundary)
    until = time.monotonic()+180
    while time.monotonic() < until:
        current = c.call('/photo-drafts/'+draft['id'])
        if current['state'] == 'COMPLETE': break
        assert current['state'] not in {'UNKNOWN','ABANDONED'}, current
        time.sleep(.5)
    else: raise AssertionError('Photo dispatch timeout')
    return c.wait({'requestId': draft['id']})

try:
    with f.test_device() as token:
        c = h.Client(token)
        try:
            c.start(); report['journeys'].append(c.journey)
            initial = text(c, '给我找上衣，风格和颜色都不限')
            evidence(c, initial, 'TOP', 'direct_search', expected_count=None)
            top = h.codes(initial)[0]
            c.wait(c.call('/actions/select', {'action': h.attachments(initial)[0]['selectionAction']}))
            pants = text(c, '保留刚才选的上衣，帮我推荐搭配的裤子，日常休闲穿')
            evidence(c, pants, 'BOTTOM', 'catalog_companion', anchor=top)
            old = set(h.codes(pants))
            fresh = c.workflow('MORE_OPTIONS')
            evidence(c, fresh, 'BOTTOM', 'refresh_keeps_anchor', anchor=top, exclude=old)
            c.close(); c.csrf = ''
            c.start(); report['journeys'].append(c.journey)
            guide = upload(c); choices = h.actions(guide)
            assert len(choices) == 2 and [a['label'] for a in choices] == ['推荐上装（保留下装）','推荐下装（保留上装）'], choices
            photo = c.call('/person-photo'); assert photo['available'] and photo['readyForTryOn'], photo
            reply = c.workflow(choices[0]['id'])
            evidence(c, reply, 'TOP', 'photo_companion')
            assert c.call('/person-photo')['photoId'] == photo['photoId']
            report['runtime'] = json.loads((ROOT/'target/runtime/preview-8092.metadata.json').read_text(encoding='utf-8-sig'))['JarSha256']
            report['status'] = 'PASS'
        finally:
            if c.csrf: c.close()
except BaseException as exc:
    report['status'] = 'FAILED'; report['failure'] = str(exc)
    raise
finally:
    save()
