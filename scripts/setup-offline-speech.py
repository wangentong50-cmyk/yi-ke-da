"""Install the local-only SenseVoice model into ignored runtime storage. No audio leaves this PC."""
from pathlib import Path
import hashlib, json, shutil, tarfile, urllib.request

ROOT = Path(__file__).resolve().parents[1]
DEST = ROOT / '.runtime/speech'
NAME = 'sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17'
BASE = 'https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/'
PUNCTUATION = 'sherpa-onnx-punct-ct-transformer-zh-en-vocab272727-2024-04-12-int8'

def download(url, path):
    if path.exists(): return
    partial = path.with_suffix(path.suffix + '.partial')
    with urllib.request.urlopen(url, timeout=60) as response, partial.open('wb') as output:
        shutil.copyfileobj(response, output, length=1024*1024)
    partial.replace(path)

def main():
    DEST.mkdir(parents=True, exist_ok=True)
    archive = DEST / (NAME + '.tar.bz2')
    model = DEST / NAME
    if not (model / 'model.int8.onnx').is_file():
        download(BASE + archive.name, archive)
        with tarfile.open(archive) as package:
            for member in package.getmembers():
                relative = Path(member.name)
                if not member.isfile() or relative.is_absolute() or '..' in relative.parts: continue
                if relative.parts[0] != NAME: continue
                if relative.name not in {'model.int8.onnx', 'tokens.txt', 'zh.wav'}: continue
                target = DEST / relative
                target.parent.mkdir(parents=True, exist_ok=True)
                with package.extractfile(member) as source, target.open('wb') as output: shutil.copyfileobj(source, output)
    download(BASE + 'silero_vad.onnx', DEST / 'silero_vad.onnx')
    punctuation=DEST/PUNCTUATION/'model.int8.onnx'
    if not punctuation.is_file():
        archive=DEST/(PUNCTUATION+'.tar.bz2')
        download('https://github.com/k2-fsa/sherpa-onnx/releases/download/punctuation-models/'+archive.name,archive)
        with tarfile.open(archive) as package:
            for member in package.getmembers():
                relative=Path(member.name)
                if member.isfile() and not relative.is_absolute() and '..' not in relative.parts and relative.parts[0]==PUNCTUATION and relative.name=='model.int8.onnx':
                    punctuation.parent.mkdir(parents=True,exist_ok=True)
                    with package.extractfile(member) as source,punctuation.open('wb') as target:shutil.copyfileobj(source,target)
    files = [model/'model.int8.onnx', model/'tokens.txt', DEST/'silero_vad.onnx',punctuation]
    for file in files:
        if not file.is_file() or file.stat().st_size < 100: raise RuntimeError('Incomplete model: ' + file.name)
    report = {'engine': 'SenseVoice int8 / sherpa-onnx', 'modelDirectory': str(model),
              'files': {str(p.relative_to(DEST)): {'bytes': p.stat().st_size, 'sha256': hashlib.sha256(p.read_bytes()).hexdigest()} for p in files},
              'source': BASE, 'audioCloudRequests': False}
    (DEST / 'installation.json').write_text(json.dumps(report, indent=2), encoding='utf8')
    print(json.dumps({'installed': True, 'files': len(files), 'modelBytes': files[0].stat().st_size}))

if __name__ == '__main__': main()
