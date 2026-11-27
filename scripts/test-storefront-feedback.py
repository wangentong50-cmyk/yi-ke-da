"""Real HTTP feedback, member scope and exact outfit restore probe on localhost.

Uses a dedicated pre-provisioned validation device and new disposable journeys.
Does not touch customer sessions, log credentials, or submit virtual try-on.
"""
import hashlib
import http.cookiejar
import json
import pathlib
import secrets
import time
import urllib.error
import urllib.request
import uuid

BASE = 'http://127.0.0.1:8092/api/storefront'
REPORT = pathlib.Path('target/storefront-feedback-live-report.json')
results = {}

class Client:
    def __init__(self, activation_token=None):
        self.jar = http.cookiejar.CookieJar()
        self.opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(self.jar))
        self.csrf = ''
        self.journey = ''
        self._activation_token = activation_token or 'auto-board-live-probe-token-20260930'

    def call(self, path, body=None, method=None, raw=False, content_type='application/json', request_id=None):
        headers = {'X-Storefront-Request-ID': request_id or str(uuid.uuid4())}
        if self.csrf:
            headers['X-Storefront-CSRF'] = self.csrf
        if body is not None:
            headers['Content-Type'] = content_type
            if not isinstance(body, bytes):
                body = json.dumps(body).encode()
        req = urllib.request.Request(BASE + path, body, headers, method=method or ('POST' if body is not None else 'GET'))
        try:
            with self.opener.open(req, timeout=60) as response:
                data = response.read()
                return data if raw else json.loads(data) if data else {}
        except urllib.error.HTTPError as error:
            raise AssertionError(f'{path}: HTTP {error.code}, {error.read().decode()[:500]}') from None

    def start(self, member=False):
        self.call('/device/activate', {'activationToken': self._activation_token})
        if member:
            unique = 'feedback_probe_' + uuid.uuid4().hex[:12]
            session = self.call('/members/register', {'loginName': unique, 'password': secrets.token_urlsafe(24), 'displayName': '偏好验收账号'})
        else:
            session = self.call('/sessions/guest', {})
        self.set_session(session)

    def set_session(self, session):
        self.csrf = session['csrfToken']
        self.journey = session['journeyId']
        assert self.csrf and self.journey

    def wait(self, queued):
        if 'requestId' not in queued:
            return queued  # Completed idempotent submissions can return the saved response directly.
        request_id = queued['requestId']
        until = time.monotonic() + 240
        while time.monotonic() < until:
            state = self.call('/requests/' + request_id)
            if state['state'] in ('COMPLETE', 'FAILED'):
                assert state['httpStatus'] == 200, (state['httpStatus'], state.get('response'))
                return state['response']
            time.sleep(.5)
        raise AssertionError('Operation timeout')

    def message(self, scenario):
        boundary = 'Probe' + uuid.uuid4().hex
        body = (f'--{boundary}\r\nContent-Disposition: form-data; name="scenarioId"\r\n\r\n{scenario}\r\n--{boundary}--\r\n').encode()
        return self.wait(self.call('/messages', body, content_type='multipart/form-data; boundary=' + boundary))

    def workflow(self, action, source_request_id=None, confirm_historical=False):
        payload = {'actionId': action}
        guarded = {'TRY_ON','TRY_ON_PHOTO','TRY_ON_SINGLE','MAKE_BOARD','DISLIKE','LIKE','FIND_COMPANION',
                   'BACK_TO_CANDIDATES','MORE_OPTIONS','PREVIOUS_BATCH','NEXT_BATCH','CANCEL_TRY_ON','REPLACE_TRY_ON_PHOTO'}
        if action in guarded:
            if source_request_id is None:
                for turn in reversed(self.call('/timeline')):
                    offered = {a['id'] for a in turn.get('actions', [])}
                    alias = action in {'TRY_ON','TRY_ON_PHOTO'} and bool(offered & {'TRY_ON','TRY_ON_PHOTO'})
                    browse = action in {'MORE_OPTIONS','PREVIOUS_BATCH','NEXT_BATCH'} and any(a.get('selectionRank',0)>0 for a in turn.get('attachments',[]))
                    if turn.get('role') == 'assistant' and (action in offered or alias or browse):
                        source_request_id = turn['requestId']; break
            preview = self.call('/actions/prepare', {'actionId': action, 'sourceRequestId': source_request_id})
            assert not preview['confirmationRequired'] or confirm_historical, 'Historical target requires explicit confirmation'
            payload.update(sourceRequestId=source_request_id, contextToken=preview['contextToken'], confirmHistorical=confirm_historical)
        return self.wait(self.call('/actions/workflow', payload))

    def feedback(self, mode, action=None, feedback_id=None, request_id=None):
        return self.wait(self.call('/candidate-feedback', {'mode': mode, 'action': action, 'reasons': ['COLOR'] if mode == 'DISLIKE' else [], 'feedbackId': feedback_id}, request_id=request_id))

    def close(self):
        if self.csrf:
            self.call('/sessions/logout', {})

def attachments(reply):
    return reply.get('reply', reply).get('attachments', [])

def codes(reply):
    return [a['selectionAction']['candidateId'] for a in attachments(reply)]

def actions(reply):
    return reply.get('actions', reply.get('nextActions', reply.get('reply', {}).get('actions', [])))

def note(name):
    results[name] = True
    REPORT.write_text(json.dumps(results, ensure_ascii=False, indent=2), encoding='utf-8')
    print(name + '=PASS', flush=True)

def verify(client, member):
    initial = client.message('TOPS')
    original = codes(initial)
    assert len(original) == 6, initial.get('text')
    details = client.call('/candidate-details')
    assert details and all(d['attributes'] for d in details)
    assert all('观感' in d['materialNotice'] for d in details)
    action = attachments(initial)[0]['selectionAction']
    feedback_id = str(uuid.uuid4())
    changed = client.feedback('DISLIKE', action=action, request_id=feedback_id)
    new = codes(changed)
    assert new[0] != original[0] and new[1:] == original[1:], (original, new)
    context = client.call('/recommendation-context')
    assert context['sessionCount'] == 1 and context['profileCount'] == int(member), context
    replay = client.feedback('DISLIKE', action=action, request_id=feedback_id)
    assert codes(replay) == new
    note(('member' if member else 'guest') + '_single_replacement_local_scope_idempotent')
    if member:
        assert len(client.call('/preferences')['preferences']) == 1
        client.feedback('SAVE', feedback_id=feedback_id)
        saved = client.call('/preferences')['preferences']
        assert len(saved) == 1 and saved[0]['polarity'] == 'NEGATIVE' and saved[0]['label']
        note('member_automatic_save_and_idempotent_explicit_save')
    undone = client.feedback('UNDO', feedback_id=feedback_id)
    assert codes(undone) == original
    context = client.call('/recommendation-context')
    assert context['sessionCount'] == 0
    assert context['profileCount'] == int(member)
    note(('member' if member else 'guest') + '_undo_restores_exact_candidates')
    if member:
        client.set_session(client.call('/journeys', {}))
        context = client.call('/recommendation-context')
        assert context['sessionCount'] == 0 and context['profileCount'] == 1
        note('new_journey_keeps_account_preference_only')
        return
    # Feedback versions and browsing batches have separate acceptance checks.
    # Start a fresh guest journey to verify plain previous/next navigation.
    client.close()
    client.start()
    initial = client.message('TOPS')
    original = codes(initial)
    before = client.workflow('MORE_OPTIONS')
    before_codes = codes(before)
    assert set(before_codes).isdisjoint(original)
    previous = client.workflow('PREVIOUS_BATCH')
    assert codes(previous) == original
    following = client.workflow('NEXT_BATCH')
    assert codes(following) == before_codes
    note('previous_next_exact_batches_new_batch_is_different')
    complementary = client.wait(client.call('/actions/select', {'action': attachments(following)[0]['selectionAction']}))
    assert any(action['id'] == 'FIND_COMPANION' for action in actions(complementary))
    complementary = client.workflow('FIND_COMPANION')
    board = client.wait(client.call('/actions/select', {'action': attachments(complementary)[0]['selectionAction']}))
    board_item = attachments(board)[0]
    assert board_item['selectionRank'] == 0
    board_bytes = client.call(board_item['dataUrl'].removeprefix('/api/storefront'), raw=True)
    history = client.call('/outfit-history')
    assert history and history[0]['imageUrl'] == board_item['dataUrl']
    client.workflow('BACK_TO_CANDIDATES')
    restored = client.workflow('RESTORE_OUTFIT|' + history[0]['sourceRequestId'])
    restored_item = attachments(restored)[0]
    restored_bytes = client.call(restored_item['dataUrl'].removeprefix('/api/storefront'), raw=True)
    assert hashlib.sha256(restored_bytes).digest() == hashlib.sha256(board_bytes).digest()
    note('auto_board_history_restores_identical_image_without_generation')

if __name__ == '__main__':
    for member in (False, True):
        client = Client()
        try:
            client.start(member)
            verify(client, member)
        finally:
            client.close()
    print('FEEDBACK_LIVE_ALL_PASS', flush=True)
