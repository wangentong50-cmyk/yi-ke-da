"""Real local membership/preference acceptance using disposable accounts and an isolated terminal.

Runs text-only model calls. Never replays a customer request or submits image generation/try-on.
Credentials and cookies stay in memory. Test journeys/preferences remain available for audit.
"""
import argparse
import importlib.util
import json
import pathlib
import secrets
import time
import uuid

ROOT = pathlib.Path(__file__).resolve().parents[1]
OUT = ROOT / 'target/member-preference-fix-20261026/live-acceptance.json'


def module(name, file):
    spec = importlib.util.spec_from_file_location(name, ROOT / 'scripts' / file)
    value = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(value)
    return value


http = module('parent_preference_http', 'test-search-contract-live-matrix.py')
fixtures = module('parent_preference_fixtures', 'showcase-test-fixtures.py')


def main():
    global OUT
    args=argparse.ArgumentParser()
    args.add_argument('--primary-search',action='store_true',help='Also search after saving a primary-color preference')
    args.add_argument('--relogin-only',action='store_true',help='Isolate the black-top preference and its relogin continuation')
    args.add_argument('--output',type=pathlib.Path,default=OUT)
    args=args.parse_args()
    OUT=args.output
    rows = []
    checks = {}
    report = {'checks': checks, 'steps': rows, 'customerRequestsReplayed': False, 'imageCalls': 0}
    OUT.parent.mkdir(parents=True, exist_ok=True)
    try:
        with fixtures.test_device() as token:
            client = http.h.Client(token)
            other = http.h.Client(token)
            try:
                client.start()
                login = 'pref_scope_probe_' + uuid.uuid4().hex[:12]
                password = secrets.token_urlsafe(24)
                member = client.call('/members/register', {
                    'loginName': login, 'password': password, 'displayName': '父类别偏好验收账号'})
                client.set_session(member)
                assert member['principalType'] == 'MEMBER'
                assert client.call('/preferences')['preferences'] == []
                checks['guest_to_member_bound_to_empty_personal_profile'] = True

                def save(text, category, color, source, repeat=False):
                    request = str(uuid.uuid4())
                    rid, reply, elapsed = http.send(client, text, request_id=request)
                    events = http.audit(client, rid)
                    receipts = [e['details'] for e in events if e['kind'] == 'PREFERENCE_WRITE']
                    prefs = client.call('/preferences')['preferences']
                    found = [p for p in prefs if p['scopeType'] == 'CATEGORY'
                             and p['scopeCode'] == category and p['dimensionCode'] == 'COLOR'
                             and p['valueCode'] == color and p['polarity'] == 'NEGATIVE']
                    row = {'requestId': rid, 'input': text, 'seconds': elapsed,
                           'text': http.text(reply), 'writeResults': receipts,
                           'preferences': prefs, 'expectedScope': category}
                    rows.append(row)
                    assert len(found) == 1 and found[0]['source'] == source, row
                    assert any(r.get('status') == 'SAVED' and r.get('code') == 'COMMITTED'
                               and r.get('scopeCode') == category for r in receipts), row
                    assert '已保存' in http.text(reply), row
                    if category == 'TOP':
                        assert found[0]['scopeLabel'] == '上衣', found[0]
                    if repeat:
                        _, repeated, _ = http.send(client, text, request_id=request)
                        assert client.call('/preferences')['preferences'] == prefs
                        assert len(http.audit(client, rid)) == len(events), 'Idempotent replay reran the model/tools'
                        assert http.text(repeated) == http.text(reply)
                        checks['same_request_replay_has_no_duplicate_write_or_model_call'] = True
                    return prefs

                save('以后不要给我推荐黑色的上衣了。', 'TOP', 'BLACK', 'USER_DECLARED', repeat=True)
                checks['hard_black_top_saved_with_source_and_parent_scope'] = True
                if args.primary_search:
                    saved=client.call('/preferences')['preferences']
                    assert any('主色' in p['label'] for p in saved if p['valueCode']=='BLACK'),saved
                    for name,message,scenario in [('button-after-save','','TOPS'),
                                                   ('text-with-profile','帮我找几件上衣，按我的个人偏好来。','')]:
                        rid,reply,elapsed=http.send(client,message,scenario=scenario)
                        images=http.h.attachments(reply)
                        assert images,{'case':name,'text':http.text(reply)}
                        products=[]
                        with fixtures.database_module.database() as db,db.cursor() as cursor:
                            for image in images:
                                candidate=image.get('selectionAction',{}).get('candidateId','')
                                assert candidate.startswith('DATASET-'),candidate
                                ref,index=candidate[len('DATASET-'):].rsplit('-',1)
                                cursor.execute('''SELECT g.category_code,g.sub_category_code,g.color_primary
                                    FROM fashion_reference_garments g JOIN fashion_reference_looks l ON l.id=g.reference_look_id
                                    WHERE l.reference_code=%s AND g.item_index=%s''',(ref,int(index)))
                                item=cursor.fetchone()
                                assert item and item['category_code']=='TOP' and item['color_primary'] not in ('BLACK','UNKNOWN','BLACK_WHITE'),item
                                products.append(item)
                        events=http.audit(client,rid)
                        filters=[e['details'] for e in events if e['kind']=='PREFERENCE_FILTER']
                        assert filters and all(e.get('negativeColorCoverage')=='PRIMARY' for e in filters),filters
                        sheets=[e['details'].get('query',{}) for e in events if e['kind'] in ('SEARCH_SHEET_APPLIED','GUIDE_CONSTRAINTS')]
                        assert sheets and all(not q.get('excluded',{}).get('COLOR') for q in sheets),sheets
                        assert client.call('/preferences')['preferences']==saved
                        rows.append({'requestId':rid,'case':name,'seconds':elapsed,'text':http.text(reply),
                                     'products':products,'preferenceFilter':filters,'imageCount':len(images)})
                        checks[name+'_returns_nonblack_primary_tops_without_rewriting_preferences']=True
                if args.relogin_only:
                    before=client.call('/preferences')['preferences']
                else:
                    save('以后少推荐蓝色上衣，但蓝色仍然可以推荐，只是减少一些。',
                         'TOP', 'BLUE', 'USER_DECLARED_SOFT')
                    checks['soft_top_remains_soft'] = True
                    before = save('以后也不要给我推荐黑色外套。', 'OUTERWEAR', 'BLACK', 'USER_DECLARED')
                    checks['outerwear_is_a_separate_scope'] = True
                    rid, reply, elapsed = http.send(client, '这次不要棕色上衣，暂时不用找衣服，也不要保存成长期偏好。')
                    rows.append({'requestId': rid, 'input': 'temporary-only, no search or storage',
                                 'text': http.text(reply), 'seconds': elapsed,
                                 'writeResults': [e['details'] for e in http.audit(client, rid)
                                                  if e['kind'] == 'PREFERENCE_WRITE']})
                    assert client.call('/preferences')['preferences'] == before
                    checks['temporary_request_does_not_rewrite_durable_preferences'] = True

                client.close()
                client.csrf = ''
                client.set_session(client.call('/members/login', {'loginName': login, 'password': password}))
                after = client.call('/preferences')['preferences']
                assert after == before
                checks['logout_login_new_journey_retains_personal_preferences'] = True
                report['preferencesAfterRelogin'] = after
                if args.primary_search:
                    rid,reply,elapsed=http.send(client,'按我的长期偏好找几件上衣，不用试穿。')
                    images=http.h.attachments(reply)
                    assert images, {'case':'search-after-relogin','text':http.text(reply)}
                    products=[]
                    with fixtures.database_module.database() as db,db.cursor() as cursor:
                        for image in images:
                            candidate=image.get('selectionAction',{}).get('candidateId','')
                            assert candidate.startswith('DATASET-'),candidate
                            ref,index=candidate[len('DATASET-'):].rsplit('-',1)
                            cursor.execute('''SELECT g.category_code,g.color_primary FROM fashion_reference_garments g JOIN fashion_reference_looks l ON l.id=g.reference_look_id WHERE l.reference_code=%s AND g.item_index=%s''',(ref,int(index)))
                            item=cursor.fetchone();assert item and item['category_code']=='TOP' and item['color_primary'] not in ('BLACK','UNKNOWN','BLACK_WHITE'),item
                            products.append(item)
                    filters=[e['details'] for e in http.audit(client,rid) if e['kind']=='PREFERENCE_FILTER']
                    assert filters and all(e.get('negativeColorCoverage')=='PRIMARY' for e in filters),filters
                    rows.append({'requestId':rid,'case':'search-after-relogin','seconds':elapsed,'products':products,'preferenceFilter':filters})
                    checks['relogin_search_still_filters_black_top_primary']=True
                client.close()
                client.csrf = ''
                other.start(member=True)
                assert other.call('/preferences')['preferences'] == []
                checks['different_member_does_not_inherit_preferences'] = True
                report['passed'] = True
            finally:
                for c in (client, other):
                    if c.csrf:
                        try:
                            c.close()
                        except Exception:
                            pass
    except Exception as error:
        report['passed'] = False
        report['error'] = str(error)[:1800]
        raise
    finally:
        OUT.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
        print(json.dumps({'passed': report.get('passed'), 'checks': len(checks), 'steps': len(rows),
                          'report': str(OUT)}, ensure_ascii=False), flush=True)


if __name__ == '__main__':
    main()
