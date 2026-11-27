"""Run opt-in repository tests against disposable schemas, injecting local DB secrets only in child env.
The Java IsolatedMySqlTestDatabase validates its generated schema name before dropping it.
Never prints config values, changes the application schema, or calls model providers.
"""
import argparse,importlib.util,os,pathlib,subprocess
ROOT=pathlib.Path(__file__).resolve().parents[1]
spec=importlib.util.spec_from_file_location('localdb',ROOT/'scripts/fashion-evaluation-workbench.py');helper=importlib.util.module_from_spec(spec);spec.loader.exec_module(helper)
if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('--tests',required=True);p.add_argument('--maven',required=True);p.add_argument('--java-home',required=True);p.add_argument('--build-directory',default='target');a=p.parse_args()
 c=helper.configuration();env=os.environ.copy();env.update(PERSISTENCE_INTEGRATION='true',PERSISTENCE_JDBC_URL=c['app.persistence.jdbc-url'],PERSISTENCE_USERNAME=c['app.persistence.username'],PERSISTENCE_PASSWORD=c['app.persistence.password'],JAVA_HOME=a.java_home)
 result=subprocess.run([a.maven,'-o','-Dapp.build.directory='+a.build_directory,'-Dtest='+a.tests,'test'],cwd=ROOT,env=env,check=False)
 raise SystemExit(result.returncode)
