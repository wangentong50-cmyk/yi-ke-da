"""Real, isolated photo directions, same-photo reuse and complementary RAG checks."""
import importlib.util
import json
import pathlib
import time
import uuid

ROOT = pathlib.Path(__file__).resolve().parents[1]
def module(name, file):
    spec = importlib.util.spec_from_file_location(name, ROOT / 'scripts' / file)
    value = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(value)
    return value
h = module('direction_http', 'test-storefront-feedback.py')
f = module('direction_fixtures', 'showcase-test-fixtures.py')
fixture = pathlib.Path(r'D:\小红书\wet\纯净数据_20260801\原始套装图\017_无业游男_灰色针织Polo米白工装裤.webp')
report = {'runtime': json.loads((ROOT/'target/runtime/preview-8092.metadata.json').read_text(encoding='utf-8-sig'))['JarSha256'], 'checks': {}, 'journeys': []}
out = ROOT / 'target/own-photo-direction-live-report.json'
def save():
    out.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
def note(name, **facts):
    report['checks'][name] = {'pass': True, **facts}
    save()
    print(name + '=PASS', flush=True)
def upload(c):
    boundary = 'Directions' + uuid.uuid4().hex
    data = (f'--{boundary}\r\nContent-Disposition: form-data; name="images"; filename="public-person.webp"\r\nContent-Type: image/webp\r\n\r\n').encode()
    data += fixture.read_bytes() + f'\r\n--{boundary}--\r\n'.encode()
    draft = c.call('/photo-drafts', data, content_type='multipart/form-data; boundary=' + boundary)
    until = time.monotonic() + 180
    while time.monotonic() < until:
        current = c.call('/photo-drafts/' + draft['id'])
        if current['state'] == 'COMPLETE': break
        assert current['state'] not in {'UNKNOWN', 'ABANDONED'}, current
        time.sleep(.5)
    else: raise AssertionError('Photo dispatch timeout')
    return c.wait({'requestId': draft['id']})
def assert_guide(reply):
    choices = h.actions(reply)
    assert len(choices) == 2, reply
    assert [a['label'] for a in choices] == ['推荐上装（保留下装）', '推荐下装（保留上装）'], choices
    assert all(a['id'].startswith('OWN_MATCH|') for a in choices)
    assert len(reply['text']) < 100 and '搭配上装还是下装' in reply['text'], reply['text']
    return choices
def check_vision(c, request_id):
    with f.database_module.database() as db, db.cursor() as cur:
        cur.execute('SELECT response_json FROM storefront_web_request WHERE journey_id=%s AND request_id=%s', (c.journey, request_id))
        assert cur.fetchone()
        # These are read-only workflow checkpoints, not a full Agent plan/model turn.
        cur.execute("SELECT COUNT(*) AS n FROM fashion_recommendation_decisions WHERE journey_id=%s AND request_id=%s AND decision_kind IN ('KNOWLEDGE_RETRIEVAL','EXPERT_COLLABORATION')", (c.journey, request_id))
        assert cur.fetchone()['n'] == 0, 'Recognition unexpectedly searched/ranked before direction choice'
def evidence(c, reply, target):
    codes = h.codes(reply)
    assert len(codes) == 6 and len(set(codes)) == 6, reply
    with f.database_module.database() as db, db.cursor() as cur:
        cur.execute("SELECT g.category_code FROM fashion_reference_garments g JOIN fashion_reference_looks l ON l.id=g.reference_look_id WHERE CONCAT('DATASET-',l.reference_code,'-',g.item_index) IN (" + ','.join(['%s']*len(codes)) + ')', codes)
        rows = cur.fetchall()
        assert len(rows) == 6 and all(r['category_code'] == target for r in rows), rows
        cur.execute("SELECT request_id,snapshot_json FROM fashion_recommendation_decisions WHERE journey_id=%s AND decision_kind='KNOWLEDGE_RETRIEVAL' ORDER BY created_at DESC LIMIT 1", (c.journey,))
        row = cur.fetchone(); assert row, 'Missing MD retrieval'
        kb = json.loads(row['snapshot_json'])
        assert kb['source'] == 'TEMPORARY_IMAGE' and kb['evidence'], kb
        return {'count': len(codes), 'category': target, 'rules': [e['ruleId'] for e in kb['evidence']], 'requestId': row['request_id']}

try:
    with f.test_device() as token:
        c = h.Client(token)
        try:
            for target, label in [('TOP', '推荐上装'), ('BOTTOM', '推荐下装')]:
                c.start(); report['journeys'].append(c.journey)
                consent = c.call('/journeys/' + c.journey + '/photo-consent')
                c.call('/journeys/' + c.journey + '/photo-consent', {'consentVersion': consent['consentVersion'], 'granted': True})
                guide = upload(c); choices = assert_guide(guide)
                note('photo_two_directions_' + target.lower(), labels=[a['label'] for a in choices])
                photo = c.call('/person-photo'); assert photo['available'] and photo['readyForTryOn'], photo
                if target == 'TOP':
                    queued = c.call('/messages/from-current-photo', {'photoId': photo['photoId']})
                    reused = c.wait(queued); choices = assert_guide(reused)
                    check_vision(c, queued['requestId'])
                    note('same_photo_reuse_still_two_directions', requestId=queued['requestId'])
                selected = next(a for a in choices if label in a['label'])
                reply = c.workflow(selected['id'])
                note('exact_anchor_to_six_' + target.lower(), **evidence(c, reply, target))
                after = c.call('/person-photo')
                assert after['photoId'] == photo['photoId'] and after['readyForTryOn']
                c.close(); c.csrf = ''
            report['status'] = 'PASS'
        finally:
            if c.csrf: c.close()
except BaseException as exc:
    report['status'] = 'FAILED'; report['failure'] = str(exc)
    raise
finally:
    save()
