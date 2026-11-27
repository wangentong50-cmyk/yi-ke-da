"""Isolated catalog/OR/refinement and saved-delivery recovery against the running storefront."""
import argparse,hashlib,importlib.util,json,pathlib,uuid,time,urllib.request
ROOT=pathlib.Path(__file__).resolve().parents[1]
p=argparse.ArgumentParser();p.add_argument('--out',type=pathlib.Path,required=True);a=p.parse_args();a.out.mkdir(parents=True,exist_ok=True)
spec=importlib.util.spec_from_file_location('m',ROOT/'scripts/test-search-contract-live-matrix.py');m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m)
report={'usesCustomerSession':False,'checks':{},'steps':[]}
def save():(a.out/'report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2,default=str),encoding='utf-8')
def check(name,value=True):assert value,name;report['checks'][name]=True;save();print(name+'=PASS',flush=True)
def rows(sql,args=()):
 with m.fixtures.database_module.database() as db,db.cursor() as c:c.execute(sql,args);return c.fetchall()
def body(v):return v.get('reply') or v
def send(c,text):
 r,v,_=m.send(c,text_value=text);report['steps'].append({'request':r,'text':body(v).get('text'),'images':len(body(v).get('attachments') or [])});save();return r,v
def snapshot(c,r):
 result=rows('SELECT revision,fingerprint,snapshot_json FROM storefront_task_snapshots WHERE scoped_user_id=(SELECT scoped_user_id FROM storefront_journeys WHERE id=%s) AND journey_id=%s AND request_id=%s ORDER BY revision DESC LIMIT 1',(c.journey,c.journey,r));assert result,'Missing confirmed task snapshot';return result[0],json.loads(result[0]['snapshot_json'])
ready=time.monotonic()+30
while True:
 try:
  with urllib.request.urlopen(m.h.BASE.split('/api/')[0]+'/actuator/health',timeout=3) as response:assert json.load(response)['status']=='UP'
  break
 except Exception:
  if time.monotonic()>=ready:raise
  time.sleep(1)
with m.fixtures.test_device() as token:
 c=m.h.Client(token)
 try:
  c.start(member=True);report['journey']=c.journey;save()
  source,v=send(c,'从外部目录找几条蓝色长裤，只找单品，不用试穿。');original=body(v).get('attachments') or [];assert original,body(v)
  row,s=snapshot(c,source);check('single_search_has_durable_confirmed_snapshot')
  checkpoints=rows("SELECT stage FROM storefront_task_checkpoints WHERE journey_id=%s AND request_id=%s",(c.journey,source));check('retrieval_and_delivery_checkpointed',{'RETRIEVED','DELIVERED'}<={x['stage'] for x in checkpoints})
  r,v=send(c,'改成灰色或者棕色，还是要长裤。');assert body(v).get('attachments'),body(v)
  _,refined=snapshot(c,r);raw=json.dumps(refined,ensure_ascii=False);check('or_colors_preserved_in_one_confirmed_revision','GRAY' in raw and 'BROWN' in raw);check('length_survives_color_refinement','FULL_LENGTH' in raw)
  r,v=send(c,'颜色不限了，还是要长裤。');assert body(v).get('attachments'),body(v)
  _,cleared=snapshot(c,r);check('explicit_clear_does_not_restore_old_positive_colors',not any(x['operation']=='INCLUDE' and x.get('lifetime')=='TARGET' for x in cleared['colors']));check('clear_preserves_length','FULL_LENGTH' in json.dumps(cleared))
  # Seed only a post-retrieval failure record in this isolated journey. No provider/customer task is replayed.
  failed=str(uuid.uuid4());payload=rows('SELECT payload_json FROM storefront_web_request WHERE journey_id=%s AND request_id=%s',(c.journey,source))[0]['payload_json'];action='MESSAGE_RETRY|'+failed
  response={'kind':'TEXT','text':'隔离交付失败夹具，原结果保留','attachments':[],'actions':[{'id':action,'label':'按原要求重试'}]}
  staged=rows("SELECT details_json FROM storefront_task_checkpoints WHERE journey_id=%s AND request_id=%s AND revision=%s AND stage='RETRIEVED'",(c.journey,source,row['revision']))[0]['details_json']
  clone=dict(s);clone['request']=failed
  with m.fixtures.database_module.database() as db,db.cursor() as cur:
   cur.execute("INSERT INTO storefront_web_request(journey_id,request_id,request_kind,request_hash,status,payload_json,http_status,response_json,progress_json) VALUES(%s,%s,'MESSAGE',%s,'COMPLETE',%s,200,%s,%s)",(c.journey,failed,hashlib.sha256(payload.encode()).hexdigest(),payload,json.dumps(response,ensure_ascii=False),json.dumps({'internalPlanningRetry':True,'internalPlanningRetryRoot':source})))
   cur.execute('INSERT INTO storefront_task_snapshots(scoped_user_id,journey_id,request_id,revision,fingerprint,snapshot_json) VALUES(%s,%s,%s,%s,%s,%s)',(s['user'],c.journey,failed,row['revision'],row['fingerprint'],json.dumps(clone,ensure_ascii=False)))
   cur.execute("INSERT INTO storefront_task_checkpoints(scoped_user_id,journey_id,request_id,revision,stage,details_json) VALUES(%s,%s,%s,%s,'RETRIEVED',%s)",(s['user'],c.journey,failed,row['revision'],staged));db.commit()
  report['failureFixture']='isolated seeded post-retrieval failure; production rejection tested in unit tests';save()
  retry=str(uuid.uuid4());value=c.wait(c.call('/actions/workflow',{'actionId':action,'sourceRequestId':failed},request_id=retry));recovered=body(value).get('attachments') or [];assert recovered,body(value)
  events=m.audit(c,retry);(a.out/'recovery-events.json').write_text(json.dumps(events,ensure_ascii=False,indent=2,default=str),encoding='utf-8')
  check('saved_delivery_recovered_without_model_or_search',any(x['kind']=='TASK_DELIVERY_RESUMED' for x in events) and not any(x['kind'] in {'MODEL_INPUT','MAIN_SEARCH_SHEET_COMMITTED','SEARCH_SHEET_APPLIED'} for x in events))
  check('same_saved_products_returned',[x.get('selectionAction',{}).get('candidateId') for x in recovered]==[x.get('selectionAction',{}).get('candidateId') for x in original])
  _,restored=snapshot(c,retry);check('recovered_task_uses_original_color',restored['query']==s['query'] and restored['colors']==s['colors'])
  r,v=send(c,'还是这些条件，再给我找一批。');_,continued=snapshot(c,r)
  check('text_continuation_after_recovery_uses_restored_conditions',continued['query']['category']==s['query']['category'] and any(x['value']=='BLUE' and x['operation']=='INCLUDE' for x in continued['colors']))
  check('original_results_retained',any(x.get('requestId')==source and x.get('role')=='assistant' and x.get('attachments') for x in c.call('/timeline')))
  report['checks']['completed']=True;save()
 except BaseException as e:report['error']=str(e);save();raise
 finally:
  try:c.end()
  except Exception:pass
