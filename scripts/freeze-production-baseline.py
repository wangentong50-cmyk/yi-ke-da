"""Freeze source and report hashes without exporting configuration values or credentials."""
import argparse, datetime, hashlib, json, pathlib, subprocess, zipfile

ROOT = pathlib.Path(__file__).resolve().parents[1]
DENIED = {'application-local.properties', '.env', '.env.local', 'settings.xml'}

def freeze(out,jar=None):
    out.mkdir(parents=True, exist_ok=True)
    files = []
    for folder in ('src', 'scripts', '.github', 'docs', 'infra'):
        for path in (ROOT / folder).rglob('*'):
            if (path.is_file() and (path.suffix in {'.java', '.py', '.ps1', '.js', '.mjs', '.sql', '.css', '.html', '.xml', '.yml', '.yaml', '.md', '.json', '.properties'} or path.name=='Caddyfile')
                    and path.name not in DENIED and '__pycache__' not in path.parts
                    and not path.name.startswith('.env')):
                files.append(path)
    files.append(ROOT / 'pom.xml')
    files = sorted(set(files))
    manifest = {'version': 'production-baseline-v1', 'createdAtUtc': datetime.datetime.now(datetime.timezone.utc).isoformat(),
                'commit': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip(),
                'sourceFiles': [], 'evidence': [], 'secretsExcluded': True}
    with zipfile.ZipFile(out / 'source-snapshot.zip', 'w', zipfile.ZIP_DEFLATED) as archive:
        for path in files:
            data = path.read_bytes(); name = path.relative_to(ROOT).as_posix()
            archive.writestr(name, data)
            manifest['sourceFiles'].append({'path': name, 'sha256': hashlib.sha256(data).hexdigest()})
    for path in sorted(set((ROOT / 'target').glob('*report.json')) | set((ROOT / 'target').glob('expert-*.json'))):
        if path.is_file():
            manifest['evidence'].append({'path': path.relative_to(ROOT).as_posix(), 'sha256': hashlib.sha256(path.read_bytes()).hexdigest()})
    jar = jar or ROOT / 'target/ykd-summer-0.0.1-SNAPSHOT.jar'
    if jar.exists(): manifest['jarSha256'] = hashlib.sha256(jar.read_bytes()).hexdigest()
    (out / 'manifest.json').write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding='utf-8')
    print(json.dumps({'sourceFiles': len(files), 'evidenceHashes': len(manifest['evidence']), 'path': str(out)}))

if __name__ == '__main__':
    parser = argparse.ArgumentParser(); parser.add_argument('--out', type=pathlib.Path, required=True);parser.add_argument('--jar',type=pathlib.Path)
    args=parser.parse_args();freeze(args.out,args.jar)
