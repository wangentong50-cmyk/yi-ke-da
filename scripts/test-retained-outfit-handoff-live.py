"""Isolated real-model acceptance of earlier selected top + later pants, without paid try-on."""
import argparse,base64,importlib.util,json,pathlib,time,uuid
ROOT=pathlib.Path(__file__).resolve().parents[1]
p=argparse.ArgumentParser(description=__doc__);p.add_argument('--out',type=pathlib.Path,required=True);p.add_argument('--natural',action='store_true',help='Use the original conversational request without explicit tool/board wording');a=p.parse_args();a.out.mkdir(parents=True,exist_ok=True)
s=importlib.util.spec_from_file_location('m',ROOT/'scripts/test-search-contract-live-matrix.py');m=importlib.util.module_from_spec(s);s.loader.exec_module(m)
report={'usesCustomerSession':False,'naturalWording':a.natural,'steps':[],'checks':{}}
def save():(a.out/'report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2,default=str),encoding='utf-8')
def body(v):return v.get('reply') or v
def text(v):return body(v).get('text') or v.get('message','')
def imgs(v):return body(v).get('attachments') or []
def actions(v):return v.get('actions') or body(v).get('actions') or []
def record(r,v):
 report['steps'].append({'request':r,'text':text(v),'images':len(imgs(v)),'actions':actions(v)});save();return r,v
def send(c,message):r,v,_=m.send(c,text_value=message);return record(r,v)
def req(c,path,payload):
 r=str(uuid.uuid4());return record(r,c.wait(c.call(path,payload,request_id=r)))
def check(name,value=True):assert value,name;report['checks'][name]=value;save();print(name+'=PASS',flush=True)
def choose(c,v):
 options=[x for x in imgs(v) if x.get('selectionAction')];assert options,text(v)
 choice=options[0];req(c,'/actions/select',{'action':choice['selectionAction']});return choice['selectionAction']['candidateId']
def audits(c,r):
 events=m.audit(c,r);(a.out/(r+'.json')).write_text(json.dumps(events,ensure_ascii=False,indent=2,default=str),encoding='utf-8');return events
with m.fixtures.test_device() as token:
 c=m.h.Client(token)
 try:
  c.start(member=True);report['journey']=c.journey;save()
  r,v=send(c,'帮我找一件棕色衬衫，暂时只选单品，不用试穿。');audits(c,r);top=choose(c,v);report['top']=top;save()
  r,v=send(c,'现在单独找白色长裤，不用试穿。');audits(c,r);pants=choose(c,v);report['pants']=pants;save()
  r,v=send(c,'是这样的，我想让这个白色的裤子搭配我那个棕色的上衣，你把这两个放在一起搭配吧。' if a.natural else '把刚才选好的白色裤子和前面选中的棕色衬衫放在一起搭配，保留这两件原衣服，只看单品拼图，不要试穿。')
  events=audits(c,r);composed=[e['details'] for e in events if e['kind']=='RETAINED_OUTFIT_COMPOSED'];assert composed,text(v)
  actual={g['candidateCode'] for g in composed[-1]['garments']};check('exact_earlier_top_and_later_pants',actual=={top,pants})
  check('real_board_attached',bool(imgs(v)));check('tryon_buttons_available',any(x.get('id') in {'TRY_ON','TRY_ON_PHOTO'} for x in actions(v)))
  inputs=[e['details'] for e in events if e['kind']=='MODEL_INPUT']
  for role in ('ROUTER','MAIN'):
   check('both_ids_reach_'+role.lower(),any(x.get('role')==role and all(code in json.dumps(x.get('messages',[]),ensure_ascii=False) for code in (top,pants)) for x in inputs))
  check('no_anchor_mismatch',not any('搭配锚点已变化' in str(e['details']) for e in events))
  image=imgs(v)[0];url=image.get('dataUrl') or image.get('url') or image.get('imageUrl');assert url
  preview=base64.b64decode(url.split(',',1)[1]) if url.startswith('data:') else c.call(url.replace('/api/storefront','',1),raw=True)
  (a.out/'board.png').write_bytes(preview)
  r,v=send(c,'这里面棕色的这个衬衫挺好看的，帮我找条裤子搭配一下，只要是浅色的。' if a.natural else '保留之前选的那件棕色衬衫，重新给它找浅色长裤，不要用刚才白裤子做锚点，不用试穿。')
  events=audits(c,r);ranks=[e['details'] for e in events if e['kind']=='COMPANION_RANK'];assert ranks,text(v)
  check('new_companion_search_keeps_original_brown_top',ranks[-1].get('anchorCode')==top)
  if imgs(v):check('companion_candidates_returned')
  else:
   color=next((e['details'].get('constraints',[]) for e in events if e['kind']=='COLOR_POLICY'),[])
   rejected=next((e['details'].get('reasons',{}) for e in events if e['kind']=='FILTER_REJECTIONS'),{})
   assert color and all(x.get('value')=='LIGHT' and x.get('matchScope')=='TONE' and x.get('requirement')=='REQUIRED' for x in color),'Unexpected empty retrieval conditions'
   assert rejected.get('COLOR_POLICY_OR_UNKNOWN_EVIDENCE',0)>0 and actions(v),'An empty result needs recoverable, auditable evidence'
   report['retrievalOutcome']='INSUFFICIENT_VERIFIED_COLOR_DATA';check('strict_light_color_data_limit_remains_guarded')
  with m.fixtures.database_module.database() as db,db.cursor() as cur:
   cur.execute("SELECT COUNT(*) n FROM image_channel_jobs WHERE JSON_UNQUOTE(JSON_EXTRACT(payload_json,'$.journey'))=%s",(c.journey,));check('no_paid_image_jobs',cur.fetchone()['n']==0)
  check('completed')
 except Exception as error:
  report['error']=str(error);save();raise
 finally:c.close();save()
