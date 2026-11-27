"""Opt-in text-only scenario tests. Credentials are inherited by the child, never printed.
All workflow state and image providers are isolated fixtures; no customer photos or live DB writes.
"""
import importlib.util, json, os, pathlib, subprocess

ROOT = pathlib.Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location('localconfig', ROOT/'scripts/fashion-evaluation-workbench.py')
helper = importlib.util.module_from_spec(spec)
spec.loader.exec_module(helper)

if __name__ == '__main__':
    c = helper.configuration()
    env = os.environ.copy()
    env.update(FASHION_SCENARIOS_LIVE='true',
               SCENARIO_TEXT_BASE=c['spring.ai.openai.base-url'],
               SCENARIO_TEXT_KEY=c['spring.ai.openai.api-key'],
               SCENARIO_TEXT_MODEL=c.get('app.ai.model', 'deepseek-flash'),
               SCENARIO_TEXT_REASONING=os.environ.get('SCENARIO_REASONING_OVERRIDE',c.get('app.ai.planning-reasoning-effort','')),
               SCENARIO_TEXT_JSON_MODE=c.get('app.ai.structured-output.mode','JSON_OBJECT'),
               JAVA_HOME=r'D:\YOUKD\jdk-21.0.11')
    print('TEXT_TEST_CONFIG='+json.dumps({'model':env['SCENARIO_TEXT_MODEL'],
        'planningReasoningEffort':env['SCENARIO_TEXT_REASONING'],'jsonMode':env['SCENARIO_TEXT_JSON_MODE']}),flush=True)
    raise SystemExit(subprocess.run([
        r'D:\YOUKD\maven\apache-maven-3.9.9\bin\mvn.cmd', '-o',
        '-Dtest=StorefrontScenarioLiveTest,StorefrontScenarioRegressionTest,StorefrontVisualGuideServiceTest', 'test'], cwd=ROOT, env=env).returncode)
