"""Offline text/region contract tests. No microphone, network, or paid model calls."""
import unittest
from offline_speech_text import finalize,join_segments,lexical_key,merge_regions

class Punctuation:
    def __init__(self,value):self.value=value
    def add_punctuation(self,text):return self.value

class SpeechTextTests(unittest.TestCase):
    def test_no_comma_is_invented_at_vad_boundaries(self):
        self.assertEqual(join_segments(['你换一。','我想搞那种。','出去。','出去玩放松一下的。']),'你换一我想搞那种出去出去玩放松一下的')
    def test_restoration_keeps_all_words_including_filler_and_negation(self):
        raw='就是不要黑色灰色或者棕色长裤'
        result,mode=finalize([raw],Punctuation('就是，不要黑色，灰色或者棕色长裤。'))
        self.assertEqual(mode,'LOCAL_PUNCTUATION');self.assertEqual(lexical_key(result),raw)
    def test_word_rewrite_or_omission_is_rejected(self):
        for wrong in ['要黑色裤子。','不要灰色裤子。','黑色裤子。']:
            result,mode=finalize(['不要黑色裤子'],Punctuation(wrong))
            self.assertEqual(result,'不要黑色裤子');self.assertEqual(mode,'WORDS_PRESERVED_FALLBACK')
    def test_known_words_and_negation_cannot_be_split_by_new_punctuation(self):
        result,mode=finalize(['卡其色不要黑色工装长裤或者牛仔裤'],Punctuation('卡，其色，不，要黑色工，装长裤，或，者牛，仔裤。'))
        self.assertEqual(result,'卡其色，不要黑色工装长裤，或者牛仔裤。')
        self.assertEqual(mode,'LOCAL_PUNCTUATION')
        # This guard never corrects an actual ASR spelling error into a known color.
        self.assertEqual(finalize(['卡奇色'],Punctuation('卡其色。')),('卡奇色','WORDS_PRESERVED_FALLBACK'))
    def test_decimal_and_number_boundaries_are_not_changed(self):
        self.assertEqual(join_segments(['POLO。','XL。','3.5米。']),'POLO XL 3.5米')
        result,mode=finalize(['长3.5米'],Punctuation('长35米。'))
        self.assertEqual(result,'长3.5米');self.assertEqual(mode,'WORDS_PRESERVED_FALLBACK')
        result,mode=finalize(['1，2，3'],Punctuation('123。'))
        self.assertEqual(result,'1 2 3');self.assertEqual(mode,'WORDS_PRESERVED_FALLBACK')
        self.assertEqual(finalize(['气温3度'],Punctuation('气温-3度。')),('气温3度','WORDS_PRESERVED_FALLBACK'))
    def test_empty_and_missing_punctuation_model_do_not_invent_text(self):
        self.assertEqual(finalize(['。','，']),('','EMPTY'))
        self.assertEqual(finalize(['不要。','黑色。']),('不要黑色','WORDS_PRESERVED_FALLBACK'))
    def test_short_hesitations_merge_but_long_pauses_stay_bounded(self):
        regions=[(0,16000),(24000,32000),(44800,64000),(200000,216000)]
        self.assertEqual(merge_regions(regions),[(0,64000),(200000,216000)])
    def test_continuous_audio_never_merges_beyond_maximum_decode_span(self):
        self.assertEqual(merge_regions([(0,320000),(321000,640000)]),[(0,320000),(321000,640000)])

if __name__=='__main__':unittest.main()
