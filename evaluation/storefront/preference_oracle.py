"""Independent checks for new-journey black shirts and labelled supplements."""
import json

def new_journey_checks(attachments, products):
    checks=[]
    def add(name,condition,actual=None):checks.append({'name':name,'status':'PASS' if condition else 'FAIL','actual':actual})
    add('新旅程仍只展示衬衫',len(attachments)==len(products) and bool(products) and all(p.get('sub_category_code')=='SHIRT' for p in products))
    add('新旅程实际交付黑色主色衬衫',any(p.get('color_primary')=='BLACK' for p in products))
    for attachment,product in zip(attachments,products):
        actual=product.get('color_primary')
        if actual=='BLACK':continue
        match=(attachment.get('candidateSnapshot') or {}).get('colorMatch') or {}
        difference=match.get('difference','')
        secondary=[]
        for field in ('color_secondary_json','accent_colors_json'):
            value=product.get(field) or []
            secondary.extend(json.loads(value) if isinstance(value,str) else value)
        permitted=match.get('mode')=='SECONDARY' and match.get('targetColor')=='BLACK' and match.get('actualColor')==actual and 'BLACK' in secondary and any(x in difference for x in ('辅色','点缀','不是目标主色'))
        add('非黑色主色清楚标明黑色辅色补充',permitted,{'color':actual,'match':match})
    return checks
