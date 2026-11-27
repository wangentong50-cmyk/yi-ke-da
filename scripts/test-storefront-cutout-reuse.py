"""Real public-photo -> keep pants -> select two different tops; prove retained pixels and one preparation."""
import hashlib
import importlib.util
import io
import json
import sys
import pathlib
import re
import time
from PIL import Image

spec = importlib.util.spec_from_file_location('photo_probe', pathlib.Path(__file__).with_name('test-storefront-photo-guide.py'))
helper = importlib.util.module_from_spec(spec)
spec.loader.exec_module(helper)
Client, attachments = helper.Client, helper.attachments

if __name__ == '__main__':
    keep_top = '--keep-top' in sys.argv
    client = Client()
    report = {}
    log = pathlib.Path('target/storefront.out.log')
    offset = log.stat().st_size
    try:
        client.start()
        consent = client.call('/journeys/' + client.journey + '/photo-consent')
        client.call('/journeys/' + client.journey + '/photo-consent', {'consentVersion': consent['consentVersion'], 'granted': True})
        body, content_type = helper.photo_form()
        draft = client.call('/photo-drafts', body, content_type=content_type)
        until = time.monotonic() + 180
        while time.monotonic() < until:
            current = client.call('/photo-drafts/' + draft['id'])
            if current['state'] == 'COMPLETE':
                break
            assert current['state'] not in ('UNKNOWN', 'ABANDONED'), current
            time.sleep(.5)
        else:
            raise AssertionError('Photo draft timeout')
        guide = client.wait({'requestId': draft['id']})
        keep = next(a for a in guide['actions'] if ('推荐下装' if keep_top else '推荐上衣') in a['label'])
        outerwear_anchor = keep_top and '外套' in keep['label']
        reference = keep['id'].split('|')[-1]
        reply = client.workflow(keep['id'])
        choices = attachments(reply)
        assert len(choices) == 6
        boundary = client.workflow('NEXT_BATCH')
        assert '最后一批' in boundary['message'] and '过期' not in boundary['message'], boundary
        selected_ids = []
        timings = []
        boards = []
        for index in (0, 1):
            if index:
                client.workflow('BACK_TO_CANDIDATES')
            start = time.monotonic()
            board = client.wait(client.call('/actions/select', {'action': choices[index]['selectionAction']}))
            timings.append(round(time.monotonic() - start, 3))
            item = attachments(board)[0]
            assert item['selectionRank'] == 0, board
            pixels = client.call(item['dataUrl'].removeprefix('/api/storefront'), raw=True)
            pathlib.Path(f'target/cutout-reuse-board-{index+1}.png').write_bytes(pixels)
            boards.append(pixels)
            selected_ids.append(choices[index]['selectionAction']['candidateId'])
        assert selected_ids[0] != selected_ids[1]
        assert hashlib.sha256(boards[0]).digest() != hashlib.sha256(boards[1]).digest()
        first, second = [Image.open(io.BytesIO(b)).convert('RGB') for b in boards]
        # The production composer places TOP before BOTTOM and OUTERWEAR after BOTTOM.
        assert first.size == second.size == (900, 1200)
        region = (0, 100, 900, 610) if keep_top and not outerwear_anchor else (0, 635, 900, 1200)
        first_anchor = first.crop(region).tobytes()
        second_anchor = second.crop(region).tobytes()
        assert first_anchor == second_anchor, 'Retained garment pixels changed between boards'
        history = client.call('/outfit-history')
        assert len(history) >= 2
        with log.open('rb') as stream:
            stream.seek(offset)
            events = stream.read().decode('utf-8', errors='replace')
        queued = len(re.findall(r'Temporary cutout preparation queued reference=' + re.escape(reference), events))
        assert queued == 1, f'Expected one preparation, got {queued}'
        rejected = client.workflow('DISLIKE')
        remaining = attachments(rejected)
        assert len(remaining) == 6, rejected
        before = [a['selectionAction']['candidateId'] for a in choices]
        after = [a['selectionAction']['candidateId'] for a in remaining]
        assert after[1] != before[1] and after[:1] == before[:1] and after[2:] == before[2:]
        report = {'one_cutout_preparation': True, 'two_different_candidates': True,
                  'retained_anchor_pixels_identical': True, 'anchor_selection_label': keep['label'], 'anchor_category': 'OUTERWEAR' if outerwear_anchor else 'TOP' if keep_top else 'BOTTOM', 'six_candidates': True, 'two_boards_saved_in_history': True,
                  'selection_to_board_seconds': timings, 'candidate_ids': selected_ids,
                  'last_batch_boundary_preserves_selection': True, 'outfit_dislike_replaces_selected_item_only': True}
        print(json.dumps(report, ensure_ascii=False), flush=True)
    finally:
        pathlib.Path('target/storefront-cutout-reuse-top-live-report.json' if keep_top else 'target/storefront-cutout-reuse-live-report.json').write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
        client.close()
