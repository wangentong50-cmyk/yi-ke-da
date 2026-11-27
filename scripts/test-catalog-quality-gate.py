import importlib.util,pathlib,unittest
s=importlib.util.spec_from_file_location('q',pathlib.Path(__file__).with_name('catalog-quality-gate.py'));q=importlib.util.module_from_spec(s);s.loader.exec_module(q)
class QualityGateTest(unittest.TestCase):
 def fixture(self):
  catalog=[];gold=[]
  for cat,count in [('TOP',80),('BOTTOM',45),('OUTERWEAR',25)]:
   for i in range(count):
    key=cat+str(i);catalog.append(dict(id=key,sha256=key,category_code=cat,color_primary='BLUE',fit_code='REGULAR',style_tags_json='["CASUAL"]'))
    gold.append(dict(id=key,source='HUMAN',reviewer='fixture-only',visibleEvidence='fixture-only',sourceImageSha256=key,attributes=dict(category=cat,color='BLUE',fit='REGULAR',fabricAppearance='UNKNOWN',style=['CASUAL'])))
  return catalog,gold
 def test_valid_reviewed_stratified_sample(self):
  c,g=self.fixture();self.assertEqual(q.evaluate(c,g)['decision'],'CATALOG_QUALITY_PASSED')
 def test_models_are_not_humans(self):
  c,g=self.fixture();g[0]['source']='MODEL';self.assertEqual(q.evaluate(c,g)['decision'],'BLOCKED')
 def test_changed_image_and_duplicate_gold_fail(self):
  c,g=self.fixture();g[0]['sourceImageSha256']='changed';g.append(g[1]);self.assertEqual(q.evaluate(c,g)['decision'],'BLOCKED')
 def test_unknown_color_cannot_count_as_correct(self):
  c,g=self.fixture();g[0]['attributes']['color']='UNKNOWN';self.assertEqual(q.evaluate(c,g)['decision'],'BLOCKED')
 def test_hidden_material_properties_rejected(self):
  c,g=self.fixture();g[0]['attributes']['care']='dry-clean';self.assertEqual(q.evaluate(c,g)['decision'],'BLOCKED')
 def test_dispute_requires_second_reviewer(self):
  c,g=self.fixture();g[0]['disputed']=True;self.assertEqual(q.evaluate(c,g)['decision'],'BLOCKED')
if __name__=='__main__':unittest.main()
