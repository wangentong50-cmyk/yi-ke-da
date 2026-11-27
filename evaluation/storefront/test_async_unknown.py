"""A provider's uncertain state must not become failure or a duplicate submission."""
import importlib.util
from pathlib import Path
import unittest
from unittest.mock import Mock, patch

spec=importlib.util.spec_from_file_location('continuation',Path(__file__).with_name('continue_run.py'))
m=importlib.util.module_from_spec(spec)
spec.loader.exec_module(m)


class UnknownReceiptTest(unittest.TestCase):
    def test_unknown_ends_observation_without_resubmitting(self):
        client=Mock()
        client.call.return_value=[]
        episode=Mock()
        with patch.object(m.ev,'own_rows',return_value=[{'status':'UNKNOWN'}]), patch.object(m.time,'sleep') as sleep:
            with self.assertRaises(m.CaseUnassessed):
                m.wait_image(episode,client,'owned-request','existing-task','result')
        client.call.assert_called_once_with('/events')
        sleep.assert_not_called()

    def test_unknown_receipt_takes_priority_over_generic_failure_notice(self):
        client=Mock()
        client.call.return_value=[{'sourceRequestId':'owned-request','kind':'TEXT','text':'图片任务未完成'}]
        with patch.object(m.ev,'own_rows',return_value=[{'status':'UNKNOWN'}]):
            with self.assertRaises(m.CaseUnassessed):
                m.wait_image(Mock(),client,'owned-request','existing-task','result')


if __name__=='__main__':
    unittest.main()
