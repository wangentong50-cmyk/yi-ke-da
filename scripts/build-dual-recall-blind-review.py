"""Build a photo-verified blind set from the previously frozen real paired results."""
import argparse
import base64
import hashlib
import io
import json
import random
import shutil
import zipfile
from datetime import datetime, timezone
from pathlib import Path
from PIL import Image

ROOT = Path(__file__).resolve().parents[1]
DEFAULT_PRIVATE = ROOT/'.planning/2026-10-10-dual-recall-blind-review/answer-key.json'


def dump(path, data):
    path.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding='utf-8')


def build(report_path, image_root, output, inline_path, private_path):
    raw = report_path.read_bytes()
    report = json.loads(raw)
    digest = hashlib.sha256(raw).hexdigest()
    image_paths = {p.name: p for p in image_root.rglob('*.png')}
    candidates = {c['candidateCode']: c for row in report['cases']
                  for key in ('baselineFinalCandidates', 'rrfFinalCandidates') for c in row[key]}
    if private_path.exists():
        private = json.loads(private_path.read_text(encoding='utf-8'))
        if private['sourceReportSha256'] != digest:
            raise ValueError('The existing blind set belongs to another snapshot. Use new output and key paths.')
        seed = private['randomSeed']
    else:
        seed = random.SystemRandom().getrandbits(128)
    rng = random.Random(seed)
    dataset_id = 'fashion-blind-' + hashlib.sha256(f'{digest}:{seed}'.encode()).hexdigest()[:12]
    output.mkdir(parents=True, exist_ok=True)
    (output/'images').mkdir(exist_ok=True)
    private_path.parent.mkdir(parents=True, exist_ok=True)
    image_ids = {}
    image_records = []
    candidate_items = {}
    sources = {}
    for index, (cid, candidate) in enumerate(sorted(candidates.items()), 1):
        source = image_paths.get(Path(candidate['imageSourcePath']).name)
        if not source:
            raise ValueError(f'Missing public cutout for asset {candidate["imageAssetId"]}')
        image_bytes = source.read_bytes()
        if hashlib.sha256(image_bytes).hexdigest() != candidate['imageSha256']:
            raise ValueError(f'Public cutout does not match the frozen image hash: {candidate["imageAssetId"]}')
        image_key = f'C{index:03d}'
        filename = f'images/{image_key}.png'
        shutil.copyfile(source, output/filename)
        image_ids[cid] = image_key
        sources[image_key] = source
        candidate_items[cid] = dict(imageKey=image_key, imageFile=filename, name=candidate['displayName'])
        with Image.open(source) as image:
            width, height = image.size
        image_records.append(dict(imageKey=image_key, imageFile=filename, sha256=candidate['imageSha256'],
                                  width=width, height=height))
    rows = list(report['cases'])
    rng.shuffle(rows)
    left_variants = ['CURRENT_095_UNION']*(len(rows)//2) + ['RRF_TOP_30']*(len(rows)-len(rows)//2)
    rng.shuffle(left_variants)
    questions = []
    mappings = []
    for index, (case, left_variant) in enumerate(zip(rows, left_variants), 1):
        right_variant = 'RRF_TOP_30' if left_variant == 'CURRENT_095_UNION' else 'CURRENT_095_UNION'
        fields = {'CURRENT_095_UNION': 'baselineFinalCandidates', 'RRF_TOP_30': 'rrfFinalCandidates'}
        qid = f'Q{index:02d}'
        for field in fields.values():
            values = case[field]
            if len(values) != 6 or len({c['candidateCode'] for c in values}) != 6:
                raise ValueError('Every real final group must contain six unique candidates')
        questions.append(dict(questionId=qid, prompt=case['originalQuery'],
                              left=[candidate_items[c['candidateCode']] for c in case[fields[left_variant]]],
                              right=[candidate_items[c['candidateCode']] for c in case[fields[right_variant]]]))
        mappings.append(dict(questionId=qid, sourceCaseId=case['caseId'], left=left_variant, right=right_variant,
                             finalListsIdentical=case['baselineFinalIds'] == case['rrfFinalIds'],
                             baselineFinalIds=case['baselineFinalIds'], rrfFinalIds=case['rrfFinalIds']))
    public = dict(version='fashion-blind-cases-v1', datasetId=dataset_id,
                  questions=questions, imageManifest=image_records)
    dump(output/'blind-cases.json', public)
    dump(output/'ratings-template.json', dict(version='fashion-blind-ratings-v1', datasetId=dataset_id,
        source='HUMAN', judgments=[dict(questionId=q['questionId'], choice=None, reason='') for q in questions]))
    dump(private_path, dict(version='fashion-blind-key-v1', datasetId=dataset_id, randomSeed=seed,
        sourceReportSha256=digest, createdAtUtc=datetime.now(timezone.utc).isoformat(),
        questions=mappings, candidateCodes=image_ids))
    template = (ROOT/'scripts/fashion/dual-recall-blind-review.template.html').read_text(encoding='utf-8')
    shell = (ROOT/'scripts/fashion/dual-recall-blind-standalone.shell.html').read_text(encoding='utf-8')
    for size in (480, 400, 320, 240):
        thumbnails = {}
        for key, source in sources.items():
            with Image.open(source) as image:
                preview = image.convert('RGB')
                preview.thumbnail((size, size), Image.Resampling.LANCZOS)
                buffer = io.BytesIO()
                preview.save(buffer, format='WEBP', quality=78, method=6)
                thumbnails[key] = 'data:image/webp;base64,' + base64.b64encode(buffer.getvalue()).decode()
        inline_data = dict(version=public['version'], datasetId=dataset_id, questions=questions, thumbnails=thumbnails)
        encoded = json.dumps(inline_data, ensure_ascii=False, separators=(',', ':')).replace('<', '\\u003c')
        fragment = template.replace('__BLIND_DATA__', encoded)
        if len(fragment.encode()) < 950_000:
            break
    else:
        raise ValueError('Inline blind review exceeds the visualization size limit')
    inline_path.parent.mkdir(parents=True, exist_ok=True)
    inline_path.write_text(fragment, encoding='utf-8')
    # The offline document exports judgments; it does not send messages to the conversation.
    start = fragment.index("        if (!window.__BLIND_OFFLINE__ && window.openai?.sendFollowUpMessage) {")
    end = fragment.index("        } else { download(); }", start) + len("        } else { download(); }")
    offline = fragment[:start] + '        download();' + fragment[end:]
    (output/'index.html').write_text(shell.replace('__BLIND_FRAGMENT__', offline), encoding='utf-8')
    (output/'README.md').write_text(
        '# 穿搭候选盲评集\n\n打开 index.html，每题比较左右两组各六件候选，选择更合适的一组或持平。'
        '可选填写理由；完成六题后导出评分文件，再交给助手统计与解盲。\n\n'
        '题目与左右结果在 blind-cases.json，原始单品图在 images/。'
        '两组内部顺序保留真实推荐排名，左右位置逐题打乱；图片已经核对原始内容哈希。'
        '大图可直接查看，离线打开无需调用供应商。\n\n'
        '没有方案名称或预填评分。ratings-template.json 也可手工填写，choice 只能是 LEFT、RIGHT 或 TIE。'
        '请根据整组六件与题目描述的契合程度判断，候选单品图不等于已渲染出的完整搭配。\n', encoding='utf-8')
    archive = output.with_suffix('.zip')
    with zipfile.ZipFile(archive, 'w', compression=zipfile.ZIP_DEFLATED) as z:
        for file in sorted(output.rglob('*')):
            if file.is_file():
                z.write(file, file.relative_to(output.parent))
    return dict(datasetId=dataset_id, questions=len(questions), uniqueImages=len(sources),
                allImagesVerified=True, inlineBytes=inline_path.stat().st_size,
                thumbnailMaxSize=size, packageBytes=archive.stat().st_size,
                package=str(archive), viewer=str(output/'index.html'))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--report', type=Path, default=ROOT/'docs/evaluation/dual-recall-20261010/paired-report.json')
    parser.add_argument('--image-root', type=Path, default=Path('D:/小红书/wet/纯净数据_20260801/规范分割图'))
    parser.add_argument('--out', type=Path, default=ROOT/'docs/evaluation/dual-recall-20261010/blind-review')
    parser.add_argument('--inline', type=Path, default=Path('C:/Users/14987/.codex/visualizations/2026/10/10/01a12513-ab53-7180-b5e7-bef5227b2874/fashion-blind-review.html'))
    parser.add_argument('--private-key', type=Path, default=DEFAULT_PRIVATE)
    args = parser.parse_args()
    print(json.dumps(build(args.report, args.image_root, args.out, args.inline, args.private_key), ensure_ascii=False, indent=2))
