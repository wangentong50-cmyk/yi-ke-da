"""Catalog release quality on frozen public-image rows. Does not invent human labels.
Only category/color determine the objective threshold; four visible dimensions are reportable.
"""
import argparse, collections, hashlib, json, math, pathlib
VISIBLE={'category','color','fit','fabricAppearance','style'}

def wilson(correct,total):
 if not total:return None
 z=1.959963984540054;p=correct/total;d=1+z*z/total
 center=(p+z*z/(2*total))/d;half=z*math.sqrt(p*(1-p)/total+z*z/(4*total*total))/d
 return {'lower':center-half,'upper':center+half,'confidenceLevel':.95}

def evaluate(catalog,gold):
 by_id={str(r['id']):r for r in catalog};seen=set();errors=[];meters=collections.defaultdict(lambda:dict(correct=0,denominator=0,unknown=0))
 categories=collections.Counter();reviewed=0;image_groups=set()
 for row in gold:
  key=str(row.get('id',''));record=by_id.get(key)
  if not record or key in seen:errors.append('Unknown or duplicate gold ID: '+key);continue
  seen.add(key)
  if row.get('source')!='HUMAN' or not row.get('reviewer') or not row.get('visibleEvidence'):
   errors.append(key+': human reviewer and visible evidence required');continue
  if row.get('sourceImageSha256')!=record['sha256']:errors.append(key+': changed source image');continue
  attrs=row.get('attributes',{})
  if not isinstance(attrs,dict) or set(attrs)!=VISIBLE:
   errors.append(key+': only category and four visible dimensions are allowed');continue
  reviewed+=1;categories[record['category_code']]+=1;image_groups.add(record['sha256'])
  predicted={'category':record['category_code'],'color':record['color_primary'],'fit':record['fit_code'],
             'fabricAppearance':None,'style':json.loads(record['style_tags_json']) if isinstance(record.get('style_tags_json'),str) else record.get('style_tags_json')}
  # Texture/appearance tags are absent in this legacy export. Keep UNKNOWN, do not infer cotton or comfort.
  for field,value in attrs.items():
   meter=meters[(record['category_code'],field)]
   if value in ('UNKNOWN','',None):meter['unknown']+=1;continue
   meter['denominator']+=1;meter['correct']+=int(value==predicted[field])
  if row.get('disputed') and (not row.get('secondReviewer') or row['secondReviewer']==row['reviewer'] or not row.get('resolution')):
   errors.append(key+': disputed label needs independent resolution')
 report={'reviewedRows':reviewed,'sourceImageGroups':len(image_groups),'categories':dict(categories),'fields':{},'errors':errors,'decision':'BLOCKED'}
 for (category,field),v in sorted(meters.items()):
  report['fields'][category+':'+field]={**v,'accuracy':v['correct']/v['denominator'] if v['denominator'] else None,'interval':wilson(v['correct'],v['denominator'])}
 if reviewed<150:errors.append('At least 150 reviewed garments required')
 for category,count in [('TOP',80),('BOTTOM',45),('OUTERWEAR',25)]:
  if categories[category]<count:errors.append(category+': insufficient stratified sample')
  for field in ('category','color'):
   v=meters[(category,field)]
   if v['denominator']<count or v['correct']/max(1,v['denominator'])<.95:errors.append(category+': '+field+' quality threshold failed')
 if not errors:report['decision']='CATALOG_QUALITY_PASSED'
 return report

if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('--catalog',type=pathlib.Path,required=True);p.add_argument('--gold',type=pathlib.Path,required=True);p.add_argument('--out',type=pathlib.Path,required=True);p.add_argument('--require-passed',action='store_true');a=p.parse_args()
 catalog_bytes=a.catalog.read_bytes();gold_bytes=a.gold.read_bytes();report=evaluate(json.loads(catalog_bytes),json.loads(gold_bytes))
 report['catalogSha256']=hashlib.sha256(catalog_bytes).hexdigest();report['goldSha256']=hashlib.sha256(gold_bytes).hexdigest()
 a.out.parent.mkdir(parents=True,exist_ok=True);a.out.write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8')
 print(report['decision']);raise SystemExit(2 if a.require_passed and report['decision']!='CATALOG_QUALITY_PASSED' else 0)
