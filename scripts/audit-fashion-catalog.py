"""Read-only catalog coverage and provenance audit. Never calls catalog completeness 'accuracy'."""
import collections,hashlib,importlib.util,json,pathlib
ROOT=pathlib.Path(__file__).resolve().parents[1]
s=importlib.util.spec_from_file_location('catalog_helper',ROOT/'scripts/fashion-evaluation-workbench.py');h=importlib.util.module_from_spec(s);s.loader.exec_module(h)
with h.database() as db,db.cursor() as cur:
 cur.execute("""SELECT g.id,g.category_code,g.sub_category_code,g.color_primary,g.fit_code,g.pattern_code,g.style_tags_json,l.sha256
 FROM fashion_reference_garments g JOIN fashion_reference_looks l ON l.id=g.reference_look_id WHERE l.reference_status='ACTIVE' ORDER BY g.id""")
 rows=cur.fetchall()
 cur.execute('SELECT source_code,review_status,taxonomy_version,COUNT(*) n FROM fashion_annotation_revisions GROUP BY source_code,review_status,taxonomy_version')
 provenance=cur.fetchall()
 cur.execute('SELECT version FROM flyway_schema_history WHERE success=1 ORDER BY installed_rank DESC LIMIT 1');schema=cur.fetchone()
missing={k:sum(not r[k] or r[k] in ('UNKNOWN','UNSPECIFIED') for r in rows) for k in ['category_code','sub_category_code','color_primary','fit_code','pattern_code']}
image_groups=collections.defaultdict(list)
for r in rows:image_groups[r['sha256']].append(r)
fingerprint=hashlib.sha256(json.dumps(rows,sort_keys=True,default=str).encode()).hexdigest()
report={'version':'catalog-audit-v1','schemaVersion':schema['version'],'activeGarments':len(rows),'sourceImageGroups':len(image_groups),
 'snapshotHash':fingerprint,'missingOrUnknown':missing,'categoryCounts':dict(collections.Counter(r['category_code'] for r in rows)),
 'annotationProvenance':provenance,'humanAccuracy':'NOT_MEASURED','outfitAcceptance':'NOT_MEASURED',
 'qualityGate':'MANUAL_GOLD_REQUIRED','splitPolicy':'split by source-image hash, not by garment rows',
 'note':'One source photo can contain multiple garments. Its garments are one leakage group, not automatically duplicates.'}
out=ROOT/'target/fashion-catalog-audit.json';out.write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8')
print(json.dumps({k:report[k] for k in ['activeGarments','sourceImageGroups','missingOrUnknown','qualityGate']},ensure_ascii=False))
