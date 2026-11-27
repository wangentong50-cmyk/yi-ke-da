import importlib.util,json,pathlib,tempfile,unittest,hashlib,zipfile
s=importlib.util.spec_from_file_location('gate',pathlib.Path(__file__).with_name('production-release-gate.py'));g=importlib.util.module_from_spec(s);s.loader.exec_module(g)
class ReleaseGateTest(unittest.TestCase):
 def test_empty_bundle_fails_closed(self):
  with tempfile.TemporaryDirectory() as root:self.assertEqual(g.evaluate({},pathlib.Path(root))['decision'],'BLOCKED')
 def test_forged_summary_cannot_replace_raw_evidence(self):
  with tempfile.TemporaryDirectory() as root:
   report=g.evaluate(dict(schema='single-store-release-v1',policyVersion=g.multi.POLICY['version'],multiAgentBenefit={'decision':'ELIGIBLE_FOR_ISOLATED_CANARY'},artifacts={}),pathlib.Path(root))
   self.assertEqual(report['decision'],'BLOCKED');self.assertIsNone(report['multiAgentBenefit'])
 def test_changed_or_outside_artifact_is_rejected(self):
  with tempfile.TemporaryDirectory() as root:
   p=pathlib.Path(root);(p/'report.json').write_text('{}',encoding='utf-8')
   for name in ['report.json','../report.json']:
    r=g.evaluate({'artifacts':{'catalog':{'path':name,'sha256':'0'*64}}},p)
    self.assertIn('Invalid or changed artifact: catalog',r['errors'])
 def test_simulation_is_not_real_operational_evidence(self):
  with tempfile.TemporaryDirectory() as root:
   p=pathlib.Path(root);checks=[dict(name=n,status='PASSED',evidenceKind='SIMULATION',observedAt='now',operator='fixture',jarSha256='a'*64,catalogSha256='b'*64,evidenceArtifacts=['operationalChecks']) for n in g.REQUIRED_CHECKS]
   data=json.dumps(checks).encode();(p/'checks.json').write_bytes(data)
   r=g.evaluate(dict(jarSha256='a'*64,catalogSha256='b'*64,artifacts={'operationalChecks':dict(path='checks.json',sha256=hashlib.sha256(data).hexdigest())}),p)
   self.assertEqual(r['decision'],'BLOCKED');self.assertEqual(len([e for e in r['errors'] if 'real, version-bound' in e]),10)
 def test_runtime_and_source_archive_are_checked_instead_of_hash_strings_only(self):
  with tempfile.TemporaryDirectory() as root:
   p=pathlib.Path(root);source=b'class Fixture {}';name='src/main/java/Fixture.java'
   with zipfile.ZipFile(p/'runtime.jar','w') as jar:jar.writestr('BOOT-INF/classes/Fixture.class',b'unit-fixture-only')
   with zipfile.ZipFile(p/'source.zip','w') as archive:archive.writestr(name,source)
   manifest=dict(sourceFiles=[dict(path=name,sha256=hashlib.sha256(source).hexdigest())])
   (p/'manifest.json').write_text(json.dumps(manifest),encoding='utf-8')
   entries={}
   for key,file,fmt in [('runtimeJar','runtime.jar','binary'),('sourceArchive','source.zip','binary'),('sourceManifest','manifest.json','json')]:
    entries[key]=dict(path=file,sha256=hashlib.sha256((p/file).read_bytes()).hexdigest(),format=fmt)
   bundle=dict(schema='single-store-release-v2',stage='ENGINEERING',policyVersion=g.multi.POLICY['version'],
       jarSha256=entries['runtimeJar']['sha256'],sourceManifestSha256=entries['sourceManifest']['sha256'],catalogSha256='b'*64,artifacts=entries)
   r=g.evaluate(bundle,p);self.assertNotIn('Actual runtime binary and complete source archive required',r['errors'])
   with zipfile.ZipFile(p/'source.zip','w') as archive:archive.writestr(name,b'changed')
   entries['sourceArchive']['sha256']=hashlib.sha256((p/'source.zip').read_bytes()).hexdigest()
   self.assertIn('Actual runtime binary and complete source archive required',g.evaluate(bundle,p)['errors'])
 def test_engineering_stage_cannot_claim_full_release(self):
  with tempfile.TemporaryDirectory() as root:
   r=g.evaluate(dict(stage='ENGINEERING'),pathlib.Path(root))
   self.assertEqual(r['stage'],'ENGINEERING');self.assertNotEqual(r['decision'],'READY_FOR_RELEASE')
if __name__=='__main__':unittest.main()
