"""Independent evaluator policy, not the production color matcher."""
import unittest
from color_oracle import grade_light_red_policy


class LightRedPolicyTest(unittest.TestCase):
    def setUp(self):
        self.palette = {'shades': {
            'RED': {'family': 'RED'},
            'LIGHT_PINK': {'family': 'PINK'},
            'ROSE_PINK': {'family': 'RED'},
        }}

    def test_pink_family_and_explicit_pink_name_fail(self):
        for color in ('LIGHT_PINK', 'ROSE_PINK'):
            with self.subTest(color=color):
                self.assertFalse(grade_light_red_policy([{'color_primary': color}], self.palette)[0]['passed'])

    def test_red_is_accepted_and_unknown_is_not_a_pass(self):
        checks = grade_light_red_policy([{'color_primary': 'RED'}, {'color_primary': 'UNKNOWN'}], self.palette)
        self.assertTrue(checks[0]['passed'])
        self.assertIsNone(checks[1]['passed'])


if __name__ == '__main__':
    unittest.main()
