"""Real, isolated local showcase journeys. Uses the public catalog photo, never customer assets.

--case retained: natural conversation + genuine stylist/critic steps + unseen pants.
--case own: photo identification, two auto collages, history restore, confirmed outfit try-on.
No quality gains or supplier prices are inferred from these functional checks.
"""
import argparse, datetime, hashlib, importlib.util, io, json, pathlib, time, uuid
from PIL import Image

ROOT = pathlib.Path(__file__).resolve().parents[1]

def module(name, filename):
    spec = importlib.util.spec_from_file_location(name, ROOT / 'scripts' / filename)
    result = importlib.util.module_from_spec(spec); spec.loader.exec_module(result); return result

h = module('showcase_client', 'test-storefront-feedback.py')
p = module('showcase_public_photo', 'test-storefront-photo-guide.py')
fixtures=module('showcase_fixtures','showcase-test-fixtures.py')

def main(case,activation_token):
    client = h.Client(activation_token)
    directory = ROOT / 'target' / 'showcase-acceptance'; directory.mkdir(exist_ok=True)
    report = {'source': 'REAL_HTTP_CURRENT_LOCAL_SERVICE', 'case': case,
              'observedAt': datetime.datetime.now(datetime.timezone.utc).isoformat(),
              'status': 'RUNNING', 'humanQualityReviewed': False, 'checks': []}
    runtime=ROOT/'target/runtime/preview-8092.metadata.json'
    if runtime.exists():report['runtime']=json.loads(runtime.read_text(encoding='utf-8-sig'))
    path = directory / (case + '.json')
    def save(): path.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
    def note(name, facts=None):
        report['checks'].append({'name': name, 'passed': True, 'facts': facts or {}})
        save(); print(name + '=PASS', flush=True)
    def text(value):
        boundary = 'Showcase' + uuid.uuid4().hex
        body = (f'--{boundary}\r\nContent-Disposition: form-data; name="text"\r\n\r\n{value}\r\n--{boundary}--\r\n').encode()
        return client.wait(client.call('/messages', body, content_type='multipart/form-data; boundary=' + boundary))
    def selected(reply, index=0):
        return client.wait(client.call('/actions/select', {'action': h.attachments(reply)[index]['selectionAction']}))
    def image(item, filename):
        data = client.call(item['dataUrl'].removeprefix('/api/storefront'), raw=True)
        assert len(data) > 1000
        Image.open(io.BytesIO(data)).verify()
        (directory / filename).write_bytes(data)
        return data
    def upload():
        consent = client.call('/journeys/' + client.journey + '/photo-consent')
        client.call('/journeys/' + client.journey + '/photo-consent', {'consentVersion': consent['consentVersion'], 'granted': True})
        body, content_type = p.photo_form(); draft = client.call('/photo-drafts', body, content_type=content_type)
        deadline=time.monotonic()+180
        while time.monotonic()<deadline:
            current=client.call('/photo-drafts/'+draft['id'])
            if current['state']=='COMPLETE':break
            assert current['state'] not in ('UNKNOWN','ABANDONED'), current
            time.sleep(.5)
        else:raise AssertionError('Photo draft was not dispatched in time')
        reply = client.wait({'requestId': draft['id']})
        photo = client.call('/person-photo'); assert photo['available'] and photo['readyForTryOn'], photo
        return reply, photo
    try:
        client.start(); report['journeyId'] = client.journey; save()
        if case == 'retained':
            _, photo = upload(); note('first_photo_is_reusable_person_template')
            tops = client.message('TOPS'); assert len(h.attachments(tops)) == 6
            chosen = h.codes(tops)[0]; selected(tops)
            first = text('保留刚刚选好的这件上衣，帮我比较适合日常休闲的裤子，综合配色协调、版型比例与风格给我推荐。')
            assert h.attachments(first), first
            facts = client.call('/journey-insights')
            assert any(g['candidateCode'] == chosen for g in facts['state']['selectedItems']), facts['state']
            assert client.call('/person-photo') == photo
            steps = [d for d in facts['decisions'] if d['kind'] == 'EXPERT_STEP']
            results = [d for d in facts['decisions'] if d['kind'] == 'EXPERT_COLLABORATION' and d['facts']['result']['mode'] == 'LLM_CHILDREN']
            assert results and any(d['facts']['result']['modelCalls'] >= 2 and d['facts']['result']['status'] == 'PASS' for d in results), results
            assert {'STYLIST', 'CRITIC'} <= {d['facts']['role'] for d in steps}, steps
            note('real_stylist_critic_review_and_retained_top', {'count': len(h.attachments(first)), 'roles': sorted({d['facts']['role'] for d in steps}), 'collaboration': [d['facts']['result'] for d in results]})
            second = text('上衣和人物照片都保留，裤子再给我换一批，刚才已经展示过的就不要重复了。')
            assert h.attachments(second) and set(h.codes(first)).isdisjoint(h.codes(second)), second
            assert client.call('/person-photo') == photo
            note('natural_refresh_excludes_shown_keeps_photo', {'first': h.codes(first), 'second': h.codes(second)})
            more = client.workflow('MORE_OPTIONS')
            assert set(h.codes(more)).isdisjoint(set(h.codes(first)) | set(h.codes(second)))
            note('button_refresh_uses_same_rules', {'count': len(h.attachments(more))})
            report['diagnostics'] = client.call('/journey-insights')['decisions']
        else:
            guide, photo = upload()
            choices = h.actions(guide)
            assert len([a for a in choices if a['id'].startswith('OWN_MATCH|')]) >= 2, guide
            keep = next(a for a in choices if '推荐上衣' in a['label'])
            candidates = client.workflow(keep['id']); assert len(h.attachments(candidates)) == 6
            note('plain_photo_identifies_clothes_and_recommends_six_complements', {'choice': keep['label']})
            board = selected(candidates); items = h.attachments(board); assert items and items[0]['selectionRank'] == 0, board
            first_bytes = image(items[0], 'own-board-first.png')
            history = client.call('/outfit-history'); assert history and history[0]['imageUrl'] == items[0]['dataUrl']
            original_history = history[0]
            assert client.call('/person-photo') == photo
            note('candidate_selection_auto_collage_history_same_person_photo')
            returned = client.workflow('BACK_TO_CANDIDATES'); assert len(h.attachments(returned)) == 6
            second_board = selected(returned, 1); second_bytes = image(h.attachments(second_board)[0], 'own-board-second.png')
            assert hashlib.sha256(first_bytes).digest() != hashlib.sha256(second_bytes).digest()
            first_img, second_img = [Image.open(io.BytesIO(b)).convert('RGB') for b in (first_bytes, second_bytes)]
            assert first_img.size == second_img.size == (900, 1200)
            # TOP is the upper panel, retained BOTTOM is the lower panel.
            assert first_img.crop((0,635,900,1200)).tobytes() == second_img.crop((0,635,900,1200)).tobytes()
            note('reselection_reuses_identical_retained_pants_pixels')
            restored = client.workflow('RESTORE_OUTFIT|' + original_history['sourceRequestId'])
            restored_bytes = image(h.attachments(restored)[0], 'own-board-restored.png')
            assert hashlib.sha256(restored_bytes).digest() == hashlib.sha256(first_bytes).digest()
            note('restore_reuses_exact_historical_collage')
            cursor = max([e['id'] for e in client.call('/events')] + [0])
            client.workflow('TRY_ON'); assert client.call('/person-photo') == photo
            deadline = time.monotonic() + 600; event = None
            while time.monotonic() < deadline:
                events = client.call('/events?after=' + str(cursor))
                event = next((e for e in events if e['kind'] == 'IMAGE'), None)
                if event: break
                time.sleep(2)
            assert event and event.get('imageUrl'), 'Confirmed outfit try-on did not publish an image'
            result = client.call(event['imageUrl'].removeprefix('/api/storefront'), raw=True)
            assert len(result) > 10000; Image.open(io.BytesIO(result)).verify()
            (directory / 'own-tryon.png').write_bytes(result)
            note('real_confirmed_outfit_tryon_reuses_photo_and_delivers', {'imageBytes': len(result), 'taskId': event.get('taskId')})
            report['diagnostics'] = client.call('/journey-insights')['decisions']
        report['status'] = 'PASS'
    except Exception as failure:
        report['status'] = 'FAILED'; report['failure'] = str(failure)[:3000]; raise
    finally:
        save(); client.close()

if __name__ == '__main__':
    parser = argparse.ArgumentParser(); parser.add_argument('--case', choices=['retained', 'own'], required=True)
    with fixtures.test_device() as token:main(parser.parse_args().case,token)
