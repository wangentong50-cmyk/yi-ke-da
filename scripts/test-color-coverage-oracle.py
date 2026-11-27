"""The acceptance oracle must check actual primary colors, including soft preferences."""
import importlib.util,pathlib,unittest
path=pathlib.Path(__file__).with_name('test-search-contract-live-matrix.py');spec=importlib.util.spec_from_file_location('matrix',path);matrix=importlib.util.module_from_spec(spec);spec.loader.exec_module(matrix)
class CoverageOracleTest(unittest.TestCase):
    families={'BLUE':'BLUE','BLUE_GRAY':'BLUE','LIGHT_BLUE':'BLUE','RED':'RED'}
    def test_soft_preferences_have_real_primary_coverage_without_target_labels(self):
        rows=[{'primary':'BLUE_GRAY','mode':'UNSPECIFIED','target':''},{'primary':'RED','mode':'UNSPECIFIED','target':''}]
        self.assertEqual(matrix.observed_primary_families({'after':rows},self.families),{'BLUE','RED'})
    def test_a_red_accent_does_not_count_as_a_red_primary(self):
        rows=[{'primary':'BLUE','mode':'EXACT','target':'BLUE'},{'primary':'WHITE','mode':'SECONDARY','target':'RED'}]
        self.assertNotIn('RED',matrix.observed_primary_families({'after':rows},self.families))
    def test_a_model_target_label_does_not_override_the_actual_color(self):
        rows=[{'primary':'GREEN','mode':'UNSPECIFIED','target':'RED'}]
        self.assertNotIn('RED',matrix.observed_primary_families({'after':rows},self.families))
if __name__=='__main__':unittest.main()
