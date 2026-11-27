import unittest
from preference_oracle import new_journey_checks


class PreferenceOracleTest(unittest.TestCase):
    def test_black_and_labelled_supported_secondary_are_accepted(self):
        products=[{'sub_category_code':'SHIRT','color_primary':'BLACK'},
                  {'sub_category_code':'SHIRT','color_primary':'WHITE','color_secondary_json':'["BLACK"]'}]
        attachments=[{}, {'candidateSnapshot':{'colorMatch':{'mode':'SECONDARY','targetColor':'BLACK','actualColor':'WHITE','difference':'辅色含黑色'}}}]
        self.assertTrue(all(c['status']=='PASS' for c in new_journey_checks(attachments,products)))

    def test_false_or_unlabelled_secondary_does_not_pass(self):
        product={'sub_category_code':'SHIRT','color_primary':'WHITE','color_secondary_json':'[]'}
        attachment={'candidateSnapshot':{'colorMatch':{'mode':'SECONDARY','targetColor':'BLACK','actualColor':'WHITE','difference':'辅色'}}}
        checks=new_journey_checks([attachment],[product])
        self.assertEqual(checks[-1]['status'],'FAIL')
        self.assertEqual(checks[1]['status'],'FAIL')


if __name__=='__main__':unittest.main()
