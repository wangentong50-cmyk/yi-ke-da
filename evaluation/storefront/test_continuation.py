import importlib.util
import pathlib
import unittest

spec=importlib.util.spec_from_file_location('continued_eval',pathlib.Path(__file__).with_name('continue_run.py'))
m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m)


class ContinuationContracts(unittest.TestCase):
    def test_accepted_selection_with_null_inline_reply_is_not_a_finished_board(self):
        self.assertEqual(m.pictures({'accepted':True,'reply':None,'backgroundRequestId':'async'}),[])
        self.assertEqual(m.pictures({'reply':{'attachments':[{'name':'completed'}]}}),[{'name':'completed'}])
    def test_identity_requires_original_asset_owner_version_not_only_a_name_or_rank(self):
        a={'garments':[{'role':'TOP','candidateCode':'a','assetOwner':'public','assetId':'img','assetVersion':1}]}
        b={'garments':[dict(a['garments'][0],assetVersion=2)]}
        self.assertNotEqual(m.source_identity(a),m.source_identity(b))
    def test_independent_color_library_matches_reference_pair_and_identity(self):
        import numpy as np
        from skimage.color import deltaE_ciede2000
        value=float(deltaE_ciede2000(np.array([[50,2.6772,-79.7751]]),np.array([[50,0,-82.7485]]))[0])
        self.assertAlmostEqual(value,2.0425,places=4)
    def test_labelled_secondary_supplement_is_allowed_but_unexplained_other_primary_is_not(self):
        product={'id':1,'color_primary':'KHAKI','color_secondary_json':'["GRAY"]','accent_colors_json':'[]'}
        labelled={'attachments':[{'candidateSnapshot':{'colorMatch':{'mode':'SECONDARY','targetColor':'GRAY','difference':'辅色含灰色，不是目标主色'}}}]}
        self.assertTrue(all(c['passed'] for c in m.state_color_checks(labelled,[product],{'GRAY','BLACK'})))
        unexplained={'attachments':[{'candidateSnapshot':{'colorMatch':{'mode':'UNSPECIFIED'}}}]}
        self.assertFalse(all(c['passed'] for c in m.state_color_checks(unexplained,[product],{'GRAY','BLACK'})))


if __name__=='__main__':unittest.main()
