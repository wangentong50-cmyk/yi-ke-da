"""Isolated live observation of newly generated synthetic photos.

Does not start try-on or modify the user's approved historical case manifest.
Visible fixture descriptions are provisional evaluator labels, not human gold.
"""
import hashlib
import argparse
import importlib.util
import json
import pathlib
import time
from datetime import datetime, timezone

HERE = pathlib.Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location('continuation', HERE / 'continue_run.py')
runner = importlib.util.module_from_spec(spec)
spec.loader.exec_module(runner)
ev, m = runner.ev, runner.m
FIXTURES = [
    ('olive-cargo-white-tee.png', '白色短袖T恤', '橄榄绿工装长裤'),
    ('white-shirt-black-accent-blue-jeans.png', '白色长袖衬衫，胸前少量黑色图案', '深蓝牛仔长裤'),
    ('burgundy-sweater-beige-trousers.png', '酒红色长袖针织衫', '浅米色直筒长裤'),
]

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--only', action='append', help='Fixture filename to exercise')
    args = parser.parse_args()
    out = ev.ROOT / 'target/storefront-eval-20261101/synthetic-photo-probe' / datetime.now().strftime('%Y%m%d-%H%M%S')
    out.mkdir(parents=True)
    rows = []
    for filename, top, bottom in FIXTURES:
        if args.only and filename not in args.only:
            continue
        path = HERE / 'fixtures/synthetic-20261101' / filename
        e = runner.Episode(filename, out, {})
        row = {'fixture': filename, 'sha256': hashlib.sha256(path.read_bytes()).hexdigest(),
               'source': 'AI-generated fictional person; visually inspected by evaluator',
               'expectedVisible': {'top': top, 'bottom': bottom}, 'status': 'PARTIAL'}
        try:
            with m.fixtures.test_device() as token:
                c = m.h.Client(token)
                try:
                    c.start()
                    e.consent(c)
                    rid, response, _ = e.send(c, '保存这张本人照片供后续搭配使用，不要试穿。', image=path, purpose='REPLACE_PERSON')
                    row['requestId'], row['journeyId'] = rid, c.journey
                    deadline = time.monotonic() + 150
                    while time.monotonic() < deadline:
                        found = ev.own_rows('SELECT observation_id,status,result_json,source_asset_id FROM storefront_photo_observations WHERE journey_id=%s ORDER BY uploaded_at DESC LIMIT 1', (c.journey,))
                        if found and found[0]['status'] not in ('QUEUED', 'RUNNING'):
                            row['observation'] = ev.sanitize(found[0])
                            break
                        time.sleep(1)
                    else:
                        row['reason'] = '后台观察超时，结果未确定'
                    if row.get('observation'):
                        follow_id, follow_response, _ = e.send(c, '保留刚上传照片里的裤子，给我找一件浅色上衣，不要试穿。')
                        row['followupRequestId'] = follow_id
                        row['followupResponse'] = ev.sanitize(follow_response)
                        row['followupAssessment'] = '仅收集真实后续响应；保留来源、商品条件和必要确认须另行核验。'
                        if not runner.pictures(follow_response):
                            views = c.call('/photo-recognition/current')
                            pending = next((v for v in views if v.get('status') == 'NEEDS_CONFIRMATION' and any(g.get('category') == 'BOTTOM' for g in v.get('result', {}).get('garments', []))), None)
                            if pending:
                                garment = next(g for g in pending['result']['garments'] if g.get('category') == 'BOTTOM')
                                fields = set(garment.get('evidence', {}).get('confirmationFields', []))
                                colors = {'olive-cargo-white-tee.png': 'OLIVE', 'white-shirt-black-accent-blue-jeans.png': 'BLUE', 'burgundy-sweater-beige-trousers.png': 'BEIGE'}
                                if fields and fields <= {'COLOR', 'CATEGORY'}:
                                    import uuid
                                    confirmed = c.call('/photo-recognition/confirm', {'id': pending['id'], 'revision': pending['revision'], 'requestId': str(uuid.uuid4()), 'garmentId': garment['anchorId'], 'mode': 'CONFIRM_FIELDS', 'color': colors[filename] if 'COLOR' in fields else None, 'category': 'BOTTOM' if 'CATEGORY' in fields else None, 'fit': None, 'pattern': None, 'polygon': []})
                                    confirm_id, confirm_response, _ = e.request(c, '/photo-recognition/continue', {'id': confirmed['id'], 'revision': str(confirmed['revision'])})
                                    row['confirmedFixtureFields'] = sorted(fields)
                                    row['confirmationRequestId'] = confirm_id
                                    row['confirmationResponse'] = ev.sanitize(confirm_response)
                finally:
                    c.close()
        except Exception as error:
            row['status'] = 'ERROR_EXECUTION'
            row['reason'] = ev.sanitize(str(error))[:1000]
        rows.append(row)
        (out / 'report.json').write_text(json.dumps({'createdAt': datetime.now(timezone.utc).isoformat(), 'cases': rows}, ensure_ascii=False, indent=2), encoding='utf-8')
        print(filename, row['status'], row.get('observation', {}).get('status'), flush=True)
    print(out, flush=True)

if __name__ == '__main__':
    main()
