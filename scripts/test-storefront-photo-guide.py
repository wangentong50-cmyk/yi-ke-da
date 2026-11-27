"""Regression probe: a plain photo upload must enter the clothing guide, not generic description.

Uses a dedicated validation device and a public model photo; no customer journey is modified.
"""
import json
import importlib.util
import pathlib
import time
import uuid

helper_spec = importlib.util.spec_from_file_location('feedback_probe', pathlib.Path(__file__).with_name('test-storefront-feedback.py'))
helper = importlib.util.module_from_spec(helper_spec)
helper_spec.loader.exec_module(helper)
Client, attachments = helper.Client, helper.attachments


def photo_form(scenario=None):
    boundary = 'PhotoGuide' + uuid.uuid4().hex
    parts = []
    if scenario:
        parts.append((f'--{boundary}\r\nContent-Disposition: form-data; name="scenarioId"\r\n\r\n{scenario}\r\n').encode())
    parts.append((f'--{boundary}\r\nContent-Disposition: form-data; name="images"; filename="public-person.jpg"\r\nContent-Type: image/jpeg\r\n\r\n').encode())
    parts.append(pathlib.Path('target/kiosk-public-person.jpg').read_bytes())
    parts.append((f'\r\n--{boundary}--\r\n').encode())
    return b''.join(parts), 'multipart/form-data; boundary=' + boundary


if __name__ == '__main__':
    client = Client()
    report = {}
    try:
        client.start()
        consent = client.call('/journeys/' + client.journey + '/photo-consent')
        client.call('/journeys/' + client.journey + '/photo-consent',
                    {'consentVersion': consent['consentVersion'], 'granted': True})
        body, content_type = photo_form()
        draft = client.call('/photo-drafts', body, content_type=content_type)
        assert not draft['workflowAction'], draft
        until = time.monotonic() + 180
        while time.monotonic() < until:
            current = client.call('/photo-drafts/' + draft['id'])
            if current['state'] == 'COMPLETE':
                break
            assert current['state'] not in ('UNKNOWN', 'ABANDONED'), current
            time.sleep(.5)
        else:
            raise AssertionError('Photo draft did not complete')
        reply = client.wait({'requestId': draft['id']})
        choices = reply['actions']
        assert len(choices) == 2 and all(a['id'].startswith('OWN_MATCH|') for a in choices), reply
        assert {a['label'] for a in choices} == {'推荐上装（保留下装）', '推荐下装（保留上装）'}, choices
        assert '搭配上装还是下装' in reply['text'] and len(reply['text']) < 100, reply['text']
        report['plain_upload_short_guide_and_exact_choices'] = True
        print('plain_upload_short_guide_and_exact_choices=PASS', flush=True)
        photo = client.call('/person-photo')
        assert photo['available'] and photo['readyForTryOn'], photo
        report['same_photo_saved_for_reuse'] = True
        tops = next(a for a in choices if '推荐上装' in a['label'])
        candidates = client.workflow(tops['id'])
        assert len(attachments(candidates)) == 6, candidates
        report['verified_bottom_anchor_recommends_six_tops'] = True
        print('verified_bottom_anchor_recommends_six_tops=PASS', flush=True)
        board = client.wait(client.call('/actions/select', {'action': attachments(candidates)[0]['selectionAction']}))
        assert attachments(board) and attachments(board)[0]['selectionRank'] == 0, board
        history = client.call('/outfit-history')
        assert history and history[0]['imageUrl'] == attachments(board)[0]['dataUrl'], history
        assert any(a['label'] == '用刚才的照片试穿' for a in board['nextActions']), board
        report['selection_auto_board_history_and_photo_reuse_action'] = True
        print('selection_auto_board_history_and_photo_reuse_action=PASS', flush=True)
    finally:
        pathlib.Path('target/storefront-photo-guide-live-report.json').write_text(
            json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
        client.close()
