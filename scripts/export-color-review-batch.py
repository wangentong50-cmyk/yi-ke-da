"""Read-only public catalog coverage and a stratified review queue; never approves labels."""
import argparse,collections,importlib.util,json,pathlib
ROOT=pathlib.Path(__file__).resolve().parents[1]
spec=importlib.util.spec_from_file_location('localdb',ROOT/'scripts/fashion-evaluation-workbench.py')
helper=importlib.util.module_from_spec(spec);spec.loader.exec_module(helper)
def export(out,limit):
    with helper.database() as db,db.cursor() as cur:
        cur.execute("""SELECT g.id,g.display_name,g.category_code,g.sub_category_code,g.color_primary,
          COALESCE(JSON_UNQUOTE(JSON_EXTRACT(g.attributes_json,'$.colorProfile.status')),'MISSING') AS evidence_status,
          COALESCE(JSON_UNQUOTE(JSON_EXTRACT(g.attributes_json,'$.colorProfile.precision')),'UNKNOWN') AS precision_code,
          COALESCE(JSON_UNQUOTE(JSON_EXTRACT(g.attributes_json,'$.colorProfile.secondaryCoverage')),'UNKNOWN') AS secondary_coverage
          FROM fashion_reference_garments g JOIN fashion_reference_looks l ON l.id=g.reference_look_id
          WHERE l.reference_status='ACTIVE' ORDER BY g.id""")
        rows=cur.fetchall()
    buckets=collections.defaultdict(list)
    for row in rows:
        if row['evidence_status']!='ACCEPTED' or row['precision_code']!='SHADE_VERIFIED':buckets[(row['category_code'],row['color_primary'])].append(row)
    batch=[]
    while len(batch)<limit and any(buckets.values()):
        for key in sorted(buckets):
            if buckets[key] and len(batch)<limit:batch.append(buckets[key].pop(0))
    out.mkdir(parents=True,exist_ok=True)
    coverage={'total':len(rows),'evidence':dict(collections.Counter(r['evidence_status'] for r in rows)),
        'precision':dict(collections.Counter(r['precision_code'] for r in rows)),'batchSize':len(batch),
        'selection':'round-robin category and declared-color buckets; not human ground truth','autoApproved':0}
    (out/'coverage.json').write_text(json.dumps(coverage,ensure_ascii=False,indent=2),encoding='utf-8')
    (out/'review-batch.json').write_text(json.dumps({'items':batch,'reviewUrl':'http://127.0.0.1:8081/admin/color-review?garmentId=ID','humanReviewed':False},ensure_ascii=False,indent=2),encoding='utf-8')
    print(json.dumps(coverage))
if __name__=='__main__':
    parser=argparse.ArgumentParser();parser.add_argument('--out',type=pathlib.Path,default=ROOT/'outputs/color-v2-review');parser.add_argument('--limit',type=int,default=40);args=parser.parse_args()
    if not 1<=args.limit<=200:parser.error('limit must be 1..200')
    export(args.out,args.limit)
