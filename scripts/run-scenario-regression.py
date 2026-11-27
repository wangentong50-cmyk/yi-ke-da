"""Full regression including opt-in MySQL tests, with a disposable schema even for legacy tests.
Credentials are passed only in child environment. No image/text live probes are enabled here.
"""
import argparse, importlib.util, json, os, pathlib, re, subprocess, urllib.parse, uuid

ROOT=pathlib.Path(__file__).resolve().parents[1]
spec=importlib.util.spec_from_file_location('scenario_config',ROOT/'scripts/fashion-evaluation-workbench.py')
helper=importlib.util.module_from_spec(spec);spec.loader.exec_module(helper)

def safe_schema(name):
    if not re.fullmatch(r'ykd_it_[a-f0-9]{20}',name):raise ValueError('Refusing an unowned schema name')
    return name

if __name__=='__main__':
    parser=argparse.ArgumentParser();parser.add_argument('--tests',default='*');args=parser.parse_args()
    config=helper.configuration();schema=safe_schema('ykd_it_'+uuid.uuid4().hex[:20])
    original=config['app.persistence.jdbc-url'];url=urllib.parse.urlsplit(original.removeprefix('jdbc:'))
    isolated='jdbc:'+urllib.parse.urlunsplit(url._replace(path='/'+schema))
    env=os.environ.copy();env.update(PERSISTENCE_INTEGRATION='true',PERSISTENCE_JDBC_URL=isolated,
        PERSISTENCE_USERNAME=config['app.persistence.username'],PERSISTENCE_PASSWORD=config['app.persistence.password'],
        JAVA_HOME=r'D:\YOUKD\jdk-21.0.11',FASHION_SCENARIOS_LIVE='false')
    report={'isolatedLegacyJdbcUrl':True,'schemaCreated':False,'schemaRemoved':False,'phase':'verify'}
    with helper.database() as database:
        try:
            with database.cursor() as c:c.execute('CREATE DATABASE `'+safe_schema(schema)+'` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci')
            report['schemaCreated']=True
            result=subprocess.run([r'D:\YOUKD\maven\apache-maven-3.9.9\bin\mvn.cmd','-o','-Dtest='+args.tests,'verify'],cwd=ROOT,env=env,check=False)
            report['exitCode']=result.returncode
        finally:
            if report['schemaCreated']:
                with helper.database() as cleanup,cleanup.cursor() as c:c.execute('DROP DATABASE `'+safe_schema(schema)+'`')
                report['schemaRemoved']=True
            (ROOT/'target/scenario-database-isolation.json').write_text(json.dumps(report,indent=2),encoding='utf8')
    raise SystemExit(report['exitCode'])
