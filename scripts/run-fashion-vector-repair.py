"""Build or verify a separate current-manifest index using the configured embedding provider.

Does not switch serving configuration; credentials are passed only through the child environment.
"""
import argparse
import importlib.util
import json
import os
import pathlib
import subprocess

ROOT = pathlib.Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location('vector_repair_config', ROOT/'scripts/fashion-evaluation-workbench.py')
config = importlib.util.module_from_spec(spec); spec.loader.exec_module(config)

def main():
    p=argparse.ArgumentParser()
    p.add_argument('mode', choices=['build','compare'])
    p.add_argument('--collection', required=True)
    args=p.parse_args()
    settings=config.configuration()
    env=os.environ.copy(); env['JAVA_HOME']=r'D:\YOUKD\jdk-21.0.11'
    key=settings.get('app.fashion.semantic.embedding-api-key','')
    if not key or key=='not-configured':
        for name in ['src/main/resources/application.properties','src/main/resources/application-local.properties','application-local.properties']:
            file=ROOT/name
            if not file.exists(): continue
            for line in file.read_text(encoding='utf-8-sig').splitlines():
                k, sep, v=line.partition('=')
                if sep and k.strip()=='app.fashion.semantic.embedding-api-key' and v.strip() and not v.strip().startswith('${') and v.strip()!='not-configured': key=v.strip()
    if not key or key=='not-configured': raise RuntimeError('Embedding credentials are not configured')
    env['DASHSCOPE_API_KEY']=key
    # External local properties may explicitly contain not-configured, which overrides
    # the fallback placeholder. Spring's JSON property source overrides that value.
    env['SPRING_APPLICATION_JSON']=json.dumps({'app.fashion.semantic.embedding-api-key':key})
    env['SPRING_PROFILES_ACTIVE']='local'
    test='FashionSemanticShadowIndexLiveProbeTest' if args.mode=='build' else 'FashionSemanticShadowComparisonLiveProbeTest'
    commands=[r'D:\YOUKD\maven\apache-maven-3.9.9\bin\mvn.cmd', '-q', '-Dtest='+test,
              '-Dfashion.rag.v11.shadow.collection='+args.collection,
              '-Dapp.production-reliability.required=false', '-Dilink.enabled=false', '-Dapp.reminder.enabled=false']
    if args.mode=='build': commands += ['-Dfashion.rag.v11.shadow.build.live=true','-Dfashion.rag.v11.shadow.report=target/vector-repair-build.json']
    else: commands += ['-Dfashion.rag.v11.shadow.compare.live=true','-Dfashion.rag.v11.shadow.queries=target/vector-repair-queries.json','-Dfashion.rag.v11.shadow.comparison.report=target/vector-repair-comparison.json']
    commands += ['test']
    # Provider or framework messages may contain internals; keep raw logs local.
    with (ROOT/('target/vector-repair-'+args.mode+'.log')).open('w',encoding='utf-8') as log:
        result=subprocess.run(commands,env=env,cwd=ROOT,stdout=log,stderr=subprocess.STDOUT)
    print('VECTOR_REPAIR_'+args.mode.upper()+('='+'PASS' if result.returncode==0 else '=FAILED'),flush=True)
    return result.returncode
if __name__=='__main__': raise SystemExit(main())
