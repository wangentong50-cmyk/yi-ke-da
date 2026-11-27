"""Read-only catalog baseline and manual-gold evaluation. No private photos or account data.
python scripts/fashion-evaluation-workbench.py export --out target/fashion-evaluation
python scripts/fashion-evaluation-workbench.py evaluate --gold labels.json --predictions predictions.json --out target/fashion-evaluation
"""
import argparse, hashlib, json, os, pathlib, random, re, urllib.parse

ROOT = pathlib.Path(__file__).resolve().parents[1]

def configuration():
    values = {}
    # Match local Spring precedence: external local settings override legacy classpath settings.
    for p in [ROOT/'src/main/resources/application.properties', ROOT/'src/main/resources/application-local.properties', ROOT/'application-local.properties']:
        if p.exists():
            for line in p.read_text(encoding='utf-8-sig').splitlines():
                if line.strip() and not line.lstrip().startswith('#') and '=' in line:
                    key, value = line.split('=', 1); values[key.strip()] = value.strip()
    def resolve(value,trail=()):
        def replacement(match):
            name,_,fallback=match[1].partition(':')
            if name in trail:raise ValueError('Cyclic local configuration reference')
            target=os.environ.get(name,values.get(name,fallback))
            return resolve(target,trail+(name,))
        for _ in range(32):
            if '${' not in value:return value
            updated=re.sub(r'\$\{([^{}]*)\}',replacement,value)
            if updated==value:raise ValueError('Unresolved local configuration placeholder')
            value=updated
        raise ValueError('Local configuration nesting exceeds limit')
    return {k:resolve(v,(k,)) for k,v in values.items()}

def database():
    import pymysql
    c=configuration(); url=urllib.parse.urlparse(c['app.persistence.jdbc-url'].removeprefix('jdbc:'))
    return pymysql.connect(host=url.hostname,port=url.port or 3306,user=c['app.persistence.username'],password=c['app.persistence.password'],
        database=url.path.strip('/'),charset='utf8mb4',cursorclass=pymysql.cursors.DictCursor,read_timeout=20,write_timeout=20)

def dump(path, value):
    path.write_text(json.dumps(value,ensure_ascii=False,indent=2,default=str),encoding='utf-8')

def export(out):
    with database() as db, db.cursor() as cur:
        cur.execute('''SELECT g.id,g.reference_look_id,g.item_index,g.display_name,g.category_code,g.sub_category_code,
          g.color_primary,g.fit_code,g.pattern_code,g.material_tags_json,g.style_tags_json,l.sha256,l.source_file_name
          FROM fashion_reference_garments g JOIN fashion_reference_looks l ON l.id=g.reference_look_id
          WHERE l.reference_status='ACTIVE' ORDER BY g.id''')
        catalog=cur.fetchall()
        cur.execute('SELECT version FROM flyway_schema_history WHERE success=1 ORDER BY installed_rank DESC LIMIT 1')
        schema=cur.fetchone()
    for c in catalog:
        c['split']='heldout' if int(hashlib.sha256(c['sha256'].encode()).hexdigest()[:8],16)%10>=7 else 'development'
        c['canonicalCategory']='POLO' if c['sub_category_code']=='POLO_SHIRT' else c['sub_category_code']
    dump(out/'catalog.json',catalog)
    sample=[]; rng=random.Random(20261001)
    for category,count in [('TOP',80),('BOTTOM',45),('OUTERWEAR',25)]:
        pool=[c for c in catalog if c['category_code']==category]; rng.shuffle(pool); sample.extend(pool[:count])
    dump(out/'annotation-sample.json',{'source':'stratified-public-catalog','humanGold':False,'items':sample})
    dump(out/'human-gold-template.json',[
        {'id':str(r['id']),'source':'UNREVIEWED','reviewer':'','visibleEvidence':'',
         'sourceImageSha256':r['sha256'],'sourceFile':r['source_file_name'],'split':r['split'],
         'attributes':{'category':'UNKNOWN','color':'UNKNOWN','fit':'UNKNOWN','fabricAppearance':'UNKNOWN','style':'UNKNOWN'},
         'disputed':False,'secondReviewer':'','resolution':''} for r in sample])
    queries=[]
    for scene in ['日常休闲','通勤']:
        for style in ['简约','运动','街头','商务休闲','复古','自然']:
            for slot in ['TOP','BOTTOM']:
                for variant in range(10):
                    queries.append({'id':f'q-{len(queries)+1:03d}','scene':scene,'style':style,'targetSlot':slot,
                        'query':f'{scene}穿着，{style}风格，挑选'+('上衣' if slot=='TOP' else '下装')+'，'+['不限颜色','黑色','蓝色','白色','比当前款式更合身','比当前款式更宽松','不要牛仔','不要图案','长款','短款'][variant],
                        'variant':variant,'source':'engineered-contract-fixture','humanGold':False,
                        'constraint':['none','black','blue','white','closer-fit','looser-fit','no-denim','no-pattern','long','short'][variant]})
    dump(out/'retrieval-cases.json',queries)
    turns=[]
    for scene in ['日常休闲','通勤']:
        for slot in ['TOP','BOTTOM']:
            for variant in range(30):
                turns.append({'id':f'turn-{len(turns)+1:03d}','scene':scene,'targetSlot':slot,
                    'source':'engineered-contract-fixture','humanGold':False,
                    'variant':variant,'anchorPublicLookId':catalog[variant % len(catalog)]['reference_look_id'],
                    'mutation':['none','reject-one-without-reason','category-fit-feedback','new-photo','new-journey','old-button'][variant%6],
                    'steps':['upload-outfit-photo','choose-retained-garment','recommend-complement',
                        'select-candidate','auto-compose','confirm-try-on','reuse-current-person-photo'],
                    'invariant':'Retained garment identity and person-photo ownership must remain unchanged.'})
    dump(out/'multi-turn-cases.json',turns)
    pairs=[]
    anchors=[c for c in catalog if c['category_code'] in ('TOP','BOTTOM')]
    for n in range(120):
        anchor=anchors[n % len(anchors)]
        slot='BOTTOM' if anchor['category_code']=='TOP' else 'TOP'
        pool=[c for c in catalog if c['category_code']==slot and c['split']==anchor['split']]
        candidates=rng.sample(pool,min(6,len(pool)))
        for c in candidates:
            pairs.append({'queryId':f'pair-{n+1:03d}','candidateId':str(c['id']),
                'scene':['日常休闲','通勤'][n%2],
                'style':['简约','运动','街头','商务休闲','复古','自然'][(n//2)%6],
                'split':anchor['split'],'anchorId':str(anchor['id']),
                'anchorFile':anchor['source_file_name'],'candidateFile':c['source_file_name'],
                'anchorImageSha256':anchor['sha256'],'candidateImageSha256':c['sha256'],
                'source':'engineered-public-pair-review-pool','humanGold':False,
                'note':'Random review pool; not an Agent ranking or validated outfit.'})
    dump(out/'pair-review-templates.json',{'items':pairs,'humanGold':False})
    raw=(out/'catalog.json').read_bytes()
    dump(out/'manifest.json',{'version':'fashion-evaluation-20261001-v1','schema':schema,'catalogCount':len(catalog),
        'catalogSha256':hashlib.sha256(raw).hexdigest(),'annotationSampleCount':len(sample),'retrievalCaseCount':len(queries),
        'multiTurnCaseCount':len(turns),'pairReviewQueryCount':120,'pairReviewRowCount':len(pairs),
        'splitGroup':'source-image-sha256','manualLabelCount':0,
        'qualityGate':'BLOCKED_UNTIL_HUMAN_GOLD','note':'Engineered variants are test templates, not independent human-labeled examples.'})
    print(json.dumps({'catalog':len(catalog),'manualSample':len(sample),'queries':len(queries),'turnTemplates':len(turns)}))

def evaluate(gold_path,predictions_path,out):
    gold=json.loads(gold_path.read_text(encoding='utf-8')); predictions=json.loads(predictions_path.read_text(encoding='utf-8'))
    if not isinstance(gold,list) or not isinstance(predictions,list): raise ValueError('Expected lists')
    p={str(r['id']):r for r in predictions}; fields={}
    for row in gold:
        if row.get('source')!='HUMAN' or not row.get('reviewer'): raise ValueError('Gold requires HUMAN source and reviewer')
        for field,value in row.get('attributes',{}).items():
            if value in ('UNKNOWN','',None):continue
            meter=fields.setdefault(field,{'correct':0,'denominator':0,'missingPrediction':0})
            meter['denominator']+=1; guess=p.get(str(row['id']),{}).get('attributes',{}).get(field)
            meter['correct']+=int(guess==value);meter['missingPrediction']+=int(guess is None)
    for meter in fields.values():meter['accuracy']=meter['correct']/meter['denominator']
    dump(out/'human-attribute-report.json',{'fields':fields,'goldRows':len(gold),'denominators':'per field, excluding HUMAN UNKNOWN',
        'qualityGate':'REQUIRES_REVIEW' if len(gold)<150 else 'REQUIRES_THRESHOLDS_AND_SECOND_REVIEWER',
        'note':'Attribute accuracy is not outfit satisfaction, intent accuracy, or production approval.'})
    print(json.dumps({'goldRows':len(gold),'fieldCount':len(fields)}))

if __name__=='__main__':
    parser=argparse.ArgumentParser();parser.add_argument('mode',choices=['export','evaluate']);parser.add_argument('--out',type=pathlib.Path,default=ROOT/'target/fashion-evaluation')
    parser.add_argument('--gold',type=pathlib.Path);parser.add_argument('--predictions',type=pathlib.Path);args=parser.parse_args();args.out.mkdir(parents=True,exist_ok=True)
    if args.mode=='export':export(args.out)
    else:
        if not args.gold or not args.predictions:parser.error('evaluate needs --gold and --predictions')
        evaluate(args.gold,args.predictions,args.out)
