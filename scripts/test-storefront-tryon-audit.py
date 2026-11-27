"""Public-photo real selected-outfit try-on, independent garment/person audits and protected browser delivery."""
import importlib.util
import json
import pathlib
import sys
import time

spec = importlib.util.spec_from_file_location('photo_probe', pathlib.Path(__file__).with_name('test-storefront-photo-guide.py'))
helper = importlib.util.module_from_spec(spec)
spec.loader.exec_module(helper)
client = helper.Client()
report = {}
keep_outerwear = '--keep-outerwear' in sys.argv
try:
    client.start()
    consent = client.call('/journeys/' + client.journey + '/photo-consent')
    client.call('/journeys/' + client.journey + '/photo-consent', {'consentVersion': consent['consentVersion'], 'granted': True})
    body, content_type = helper.photo_form()
    draft = client.call('/photo-drafts', body, content_type=content_type)
    until = time.monotonic() + 180
    while time.monotonic() < until:
        state = client.call('/photo-drafts/' + draft['id'])
        if state['state'] == 'COMPLETE':
            break
        assert state['state'] not in ('UNKNOWN', 'ABANDONED'), state
        time.sleep(.5)
    else:
        raise AssertionError('Photo draft timeout')
    guide = client.wait({'requestId': draft['id']})
    photo = client.call('/person-photo')
    report['photo_available'] = photo['available']
    report['photo_ready'] = photo['readyForTryOn']
    report['photo_guidance'] = photo.get('guidance', '')
    print('PUBLIC_PHOTO_CHECK', json.dumps({key: report[key] for key in ('photo_available', 'photo_ready', 'photo_guidance')}, ensure_ascii=False), flush=True)
    keep = next((a for a in guide['actions'] if ('外套' if keep_outerwear else '上衣') in a['label'] and '推荐下装' in a['label']), None)
    if keep is None:
        keep = next(a for a in guide['actions'] if '推荐下装' in a['label'])
    choices = client.workflow(keep['id'])
    options = helper.attachments(choices)
    assert len(options) == 6
    report['six_candidates'] = True
    board = client.wait(client.call('/actions/select', {'action': options[1]['selectionAction']}))
    assert helper.attachments(board)
    report['automatic_board'] = True
    report['board_action_ids'] = [a['id'] for a in board['nextActions']]
    assert 'TRY_ON' in report['board_action_ids'], 'No ready-photo try-on action: ' + json.dumps(report, ensure_ascii=False)
    board_url = helper.attachments(board)[0]['dataUrl']
    pathlib.Path('target/tryon-audit-public-board.png').write_bytes(client.call(board_url.removeprefix('/api/storefront'), raw=True))
    start = time.monotonic()
    submitted = client.workflow('TRY_ON')
    print('PUBLIC_TRYON_SUBMITTED', json.dumps({'text': submitted.get('message'), 'anchor': keep['label']}, ensure_ascii=False), flush=True)
    until = time.monotonic() + 420
    event = None
    while time.monotonic() < until:
        events = client.call('/events?after=0')
        for item in events:
            if item.get('kind') == 'IMAGE':
                event = item
                break
            if item.get('kind') == 'TEXT' and '未完成' in item.get('text', ''):
                raise AssertionError(item.get('text'))
        if event:
            break
        time.sleep(1)
    assert event and event.get('imageUrl'), 'No delivered try-on image'
    pixels = client.call(event['imageUrl'].removeprefix('/api/storefront'), raw=True)
    assert len(pixels) > 10000
    pathlib.Path('target/tryon-audit-public-result.png').write_bytes(pixels)
    replay = client.call('/events?after=0')
    assert any(e.get('id') == event['id'] for e in replay)
    report.update({'six_candidates': True, 'automatic_board': True, 'tryon_image_delivered': True,
              'completion_replayable': True, 'result_bytes': len(pixels),
              'tryon_total_seconds': round(time.monotonic() - start, 3), 'anchor': keep['label']})
    print(json.dumps(report, ensure_ascii=False), flush=True)
except Exception as failure:
    report['tryon_image_delivered'] = False
    report['failure'] = str(failure)
    raise
finally:
    pathlib.Path('target/tryon-audit-public-outerwear-report.json' if keep_outerwear else 'target/tryon-audit-public-report.json').write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
    client.close()
