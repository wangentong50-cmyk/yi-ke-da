"""Deterministic speech assembly. No word substitutions, filler deletion or user-intent rewriting."""
import re
import unicodedata

MODEL_TAG = re.compile(r'<\|[^>]*\|>')
SENTENCE_MARKS = set('，。！？；：、,!?;:…')
# Word-boundary protection only: these never replace an ASR word or choose a search color.
# A punctuation model must not split a known word that was already present in the transcript.
PROTECTED_WORDS = tuple(('卡其 多巴胺 牛仔 工装 衬衫 卫衣 上衣 下装 长裤 短裤 '
    '不要 不想 不喜欢 不接受 或者 还是 '
    '靛蓝 宝蓝 藏蓝 深蓝 浅蓝 电光蓝 湖蓝 雾霾蓝 '
    '酒红 枣红 砖红 豆沙红 玫红 暗红 深红 浅红 淡红 '
    '薄荷绿 橄榄绿 墨绿 军绿 草绿 浅绿 深绿 '
    '米白 奶白 象牙白 米黄 鹅黄 姜黄 明黄 '
    '岩灰 炭灰 深灰 浅灰 银灰 棕色 咖啡色 驼色 卡其色 '
    '薰衣草紫 丁香紫 深紫 浅紫 珊瑚橙 焦糖色 香槟色').split())

def lexical_key(text):
    return ''.join(c for c in text if not c.isspace() and not unicodedata.category(c).startswith('P'))

def numbers(text):
    return re.findall(r'[+-]?\d+(?:[./:-]\d+)*[%％]?', text)

def speech_words(text):
    text = MODEL_TAG.sub('', text)
    chars=[]
    for i,c in enumerate(text):
        decimal=c=='.' and i>0 and i+1<len(text) and text[i-1].isdigit() and text[i+1].isdigit()
        chars.append(' ' if c in SENTENCE_MARKS or c=='.' and not decimal else c)
    return re.sub(r'\s+', ' ', ''.join(chars)).strip()

def join_segments(parts):
    # A VAD break is a processing boundary, not a comma. Keep word/number spacing intact.
    result=''
    for part in parts:
        part=speech_words(part)
        if not part:continue
        space=bool(result and result[-1].isascii() and result[-1].isalnum() and part[0].isascii() and part[0].isalnum())
        result+=(' ' if space else '')+part
    return result

def clean_punctuation(text):
    # Preserve question/exclamation intent while eliminating combinations such as “。，”.
    text=MODEL_TAG.sub('',text).strip()
    return re.sub(r'[，。！？；：、,!?;:…]{2,}',lambda m: '？' if any(c in m.group() for c in '?？') else '！' if any(c in m.group() for c in '!！') else m.group()[-1],text)

def protect_word_boundaries(proposed,words):
    original=lexical_key(words)
    protected=set()
    for word in PROTECTED_WORDS:
        start=original.find(word)
        while start>=0:
            protected.update(range(start+1,start+len(word)))
            start=original.find(word,start+1)
    result=[];offset=0
    for c in proposed:
        separator=c.isspace() or unicodedata.category(c).startswith('P')
        if not separator or offset not in protected:result.append(c)
        if not separator:offset+=1
    return ''.join(result)

def finalize(parts,punctuator=None):
    words=join_segments(parts)
    if not words:return '', 'EMPTY'
    if punctuator is not None:
        try:
            proposed=clean_punctuation(punctuator.add_punctuation(words))
            # The punctuation model may add marks, never replace or remove a word/number.
            if lexical_key(proposed)==lexical_key(words) and numbers(proposed)==numbers(words):
                return protect_word_boundaries(proposed,words), 'LOCAL_PUNCTUATION'
        except Exception:
            pass
    return clean_punctuation(words), 'WORDS_PRESERVED_FALLBACK'

def merge_regions(regions,sample_rate=16000,max_gap_seconds=1.5,max_span_seconds=24):
    merged=[]
    for start,end in regions:
        if merged and start-merged[-1][1]<=sample_rate*max_gap_seconds and end-merged[-1][0]<=sample_rate*max_span_seconds:
            merged[-1]=(merged[-1][0],end)
        else:merged.append((start,end))
    return merged
