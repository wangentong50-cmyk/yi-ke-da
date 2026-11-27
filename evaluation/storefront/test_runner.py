"""Counterexamples for the judge. No network, database, model or image calls."""
import importlib.util
import pathlib
import unittest

spec = importlib.util.spec_from_file_location('runner', pathlib.Path(__file__).with_name('run.py'))
m = importlib.util.module_from_spec(spec)
spec.loader.exec_module(m)


def reply(codes):
    return {'attachments': [{'selectionRank': n + 1, 'selectionAction': {'candidateId': code}} for n, code in enumerate(codes)]}


def product(color='BLUE', length='FULL_LENGTH', category='BOTTOM', sub='JEANS'):
    return {'color_primary': color, 'length_code': length, 'category_code': category, 'sub_category_code': sub}


class JudgeTests(unittest.TestCase):
    def test_http_success_without_goods_is_not_pass(self):
        checks, _ = m.grade_items({'text': '没找到', 'attachments': []}, {})
        self.assertEqual(m.status({'checks': checks}), 'PARTIAL')
        checks, _ = m.grade_items({'text': '没找到', 'attachments': []}, {}, independently_eligible_count=2)
        self.assertEqual(m.status({'checks': checks}), 'FAIL')

    def test_short_or_untraceable_goods_cannot_pass(self):
        for index in ({'a': product(length='SHORTS_LENGTH')}, {}):
            checks, _ = m.grade_items(reply(['a']), index, category='BOTTOM', length='FULL_LENGTH', jeans=True)
            self.assertEqual(m.status({'checks': checks}), 'FAIL')

    def test_secondary_red_does_not_prove_red_primary_coverage(self):
        checks, _ = m.grade_items(reply(['a', 'b']), {'a': product('BLUE'), 'b': product('WHITE')}, colors={'RED', 'BLUE'}, coverage=True)
        self.assertEqual(m.status({'checks': checks}), 'FAIL')

    def test_color_family_shades_count_but_length_still_matters(self):
        checks, _ = m.grade_items(reply(['a', 'b']), {'a': product('CHARCOAL'), 'b': product('DARK_BROWN')}, colors={'GRAY', 'BROWN'}, coverage=True, length='FULL_LENGTH')
        self.assertEqual(m.status({'checks': checks}), 'PASS')

    def test_missing_assertions_never_become_full_pass(self):
        row = {'checks': [m.assertion('sample', True)], 'unassessed': ['视觉未评']}
        self.assertEqual(m.status(row), 'PARTIAL')
        row['checks'].append(m.assertion('sample2', False))
        self.assertEqual(m.status(row), 'FAIL')

    def test_no_cost_evidence_does_not_mean_budget_pass(self):
        self.assertEqual(m.quality_checks([])[0]['status'], 'UNASSESSED')
        self.assertEqual(m.status({'checks': m.quality_checks([])}), 'PARTIAL')

    def test_urls_and_secrets_are_not_exported(self):
        value = m.sanitize({'csrfToken': 'secret', 'imageUrl': 'http://private', 'note': 'go https://test/?token=secret', 'requestId': 'r'})
        self.assertEqual(value, {'note': 'go [URL_REMOVED]', 'requestId': 'r'})

    def test_alias_is_not_a_color_disagreement(self):
        self.assertTrue(m.same_color('NAVY', 'DARK_BLUE'))
        self.assertFalse(m.same_color('NAVY', 'LIGHT_BLUE'))

    def test_black_white_striped_fixture_uses_supported_multicolor_confirmation(self):
        import re
        schema = (m.ROOT / 'src/main/java/com/example/ykdsummer/fashion/domain/FashionColorTaxonomy.java').read_text(encoding='utf-8')
        supported = {value for call in re.findall(r'add\(([^;]+)\)', schema)
                     for value in re.findall(r'"([A-Z_]+)"', call)} | {'MULTICOLOR'}
        codes = {c for p in m.FIXTURE_CONFIRMATION_COLORS.values() for c in p.values()}
        self.assertLessEqual(codes, supported, 'Fixture answers must not send unsupported color codes')

    def test_late_cost_receipt_is_observed_without_replaying_the_business_request(self):
        from unittest.mock import patch
        first=[{'kind':'OPERATION_END','details':{}}]
        last=first+[{'kind':'EXECUTION_COST','details':{'corrections':0,'replans':0}}]
        with patch.object(m.live,'audit',side_effect=[first,last]) as audit, patch.object(m.live,'send') as send, patch.object(m.time,'sleep'):
            events=m.collect_decisions(object(),'owned-test-request')
        self.assertEqual(events,last)
        self.assertEqual(audit.call_count,2)
        send.assert_not_called()


if __name__ == '__main__':
    unittest.main()
