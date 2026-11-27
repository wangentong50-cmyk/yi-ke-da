"""Independent palette-contract checks using scikit-image, not Java matchers.

Reference: https://scikit-image.org/docs/stable/api/skimage.color
Inputs are frozen catalog/palette estimates. This is not physical garment gold.
"""
import json
import numpy as np
from skimage.color import rgb2lab,deltaE_ciede2000

PRIORITY={'EXACT':0,'INTERPRETED':1,'APPROXIMATE':2,'SAME_FAMILY':3,'SECONDARY':4}
ALIASES={'DARK_BLUE':'NAVY','NAVY_BLUE':'NAVY','IVORY':'OFF_WHITE','WINE_RED':'BURGUNDY','MAROON':'BURGUNDY'}


def code(value):return ALIASES.get(value,value)
def delta(hex_a,hex_b):
    def lab(value):
        if len(value)!=7 or not value.startswith('#'):raise ValueError('Expected #RRGGBB')
        rgb=np.array([[int(value[i:i+2],16)/255 for i in (1,3,5)]],dtype=float)
        return rgb2lab(rgb,illuminant='D65',observer='2')
    return float(deltaE_ciede2000(lab(hex_a),lab(hex_b))[0])
def secondary(row):
    values=[]
    for field in ('color_secondary_json','accent_colors_json'):
        value=row.get(field,[]);values.extend(json.loads(value) if isinstance(value,str) else value or [])
    return [code(x) for x in values]

def grade_light_red_policy(products, palette):
    """Approved rule: a pink primary is not a light-red substitute.

    Unknown color evidence remains unassessed rather than being promoted to pass.
    Other ordering and physical-color quality checks remain separate.
    """
    shades = palette['shades']
    checks = []
    for row in products:
        actual = code(row.get('color_primary'))
        shade = shades.get(actual)
        if not shade or not shade.get('family'):
            checks.append({'name': '淡红替代商品主色可判断', 'passed': None, 'actual': actual})
            continue
        checks.append({'name': '淡红替代商品不以粉色为主色',
                       'passed': shade['family'] != 'PINK' and 'PINK' not in (actual or ''),
                       'actual': {'code': actual, 'family': shade['family']}})
    return checks
def grade(matches,products,palette):
    shades=palette['shades'];checks=[]
    def add(name,condition,actual=None):checks.append({'name':name,'passed':bool(condition),'actual':actual})
    add('每张颜色卡都能对应冻结商品',len(matches)==len(products) and bool(products))
    priorities=[PRIORITY.get(m.get('mode'),99) for m in matches]
    add('准确/解释/近色/同系/辅色按层级排序',priorities==sorted(priorities),priorities)
    for match,row in zip(matches,products):
        target,actual=code(match.get('targetColor')),code(row['color_primary']);mode=match.get('mode')
        add('声明的实际主色与目录一致',code(match.get('actualColor'))==actual,{'declared':match.get('actualColor'),'catalog':row['color_primary']})
        if target not in shades or actual not in shades:
            add('目标和商品颜色属于冻结色盘',False,{'target':target,'actual':actual});continue
        same=shades[target]['family']==shades[actual]['family']
        if mode in ('EXACT','INTERPRETED'):
            add('准确/候选解释命中确有对应主色',target==actual or target==shades[target]['family'] and same,match)
        if mode=='SAME_FAMILY':add('同系补充没有跨出目标家族',same,match)
        if mode=='SECONDARY':
            supported=any(v==target or v in shades and target==shades[target]['family'] and shades[v]['family']==target for v in secondary(row))
            add('辅色补充有真实目录辅色证据',supported,{'secondary':secondary(row),'target':target})
            add('辅色补充明确说明不是目标主色',any(v in match.get('difference','') for v in ('辅色','点缀','不是目标主色')),match.get('difference'))
        observed=match.get('deltaE2000')
        if observed is not None:
            attrs=json.loads(row.get('attributes_json') or '{}');basis=match.get('basis','')
            actual_hex=shades[actual]['hex']
            if basis=='VISUAL_ANNOTATION_ESTIMATE':actual_hex=attrs.get('colors',{}).get('estimatedHex',actual_hex)
            if basis=='ORIGINAL_REGION_PIXELS_TO_PALETTE_REFERENCE':actual_hex=attrs.get('colorProfile',{}).get('primaryHex',actual_hex)
            expected=delta(shades[target]['hex'],actual_hex)
            add('色差由独立库重算，与返回值一致',abs(float(observed)-expected)<=.05,{'returned':observed,'independent':expected,'basis':basis})
            if mode=='APPROXIMATE':add('近色距离不超过已发布策略30',expected<=30.05,expected)
        if mode=='APPROXIMATE':
            families={shades[target]['family'],shades[actual]['family']}
            add('近色家族符合已发布可比范围',same or families in ({'BLUE','CYAN'},{'GREEN','CYAN'}),sorted(families))
    return checks
