"""Real isolated regressions for quote selection and primary-family evidence.

Uses new test terminals only. No customer photos; quote-choice tests deliberately
have no person photo and must not submit paid try-on. All attempts are retained.
"""
import argparse
import importlib.util
import json
import pathlib
import hashlib
import shutil
import time
import uuid

ROOT=pathlib.Path(__file__).resolve().parents[1]
spec=importlib.util.spec_from_file_location('repair_eval',ROOT/'evaluation/storefront/run.py')
ev=importlib.util.module_from_spec(spec);spec.loader.exec_module(ev)
m=ev.live
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--out',type=pathlib.Path,required=True)
args=parser.parse_args();args.out.mkdir(parents=True,exist_ok=True)
catalog=ev.freeze_catalog();index=ev.catalog_index(catalog)
shutil.copyfile(__file__,args.out/'runner-source.py')
report={'scope':'ISOLATED_REAL_HTTP','customerRequestsReplayed':False,'catalogSize':len(catalog['rows']),'runtime':json.loads((ROOT/'target/runtime/preview-8092.metadata.json').read_text('utf-8-sig')),'runnerSha256':hashlib.sha256(pathlib.Path(__file__).read_bytes()).hexdigest(),'cases':[]}


def save():ev.dump(args.out/'report.json',report)
def check(row,name,condition,actual=None):
    row['checks'].append({'name':name,'passed':bool(condition),'actual':ev.sanitize(actual)});save()
    if not condition:raise AssertionError(name)
def send(c,row,text,quotes=None):
    if quotes is None:rid,reply,elapsed=m.send(c,text_value=text)
    else:
        for quote in quotes:c.call('/image-quotes/prepare',quote)
        boundary='Repair'+uuid.uuid4().hex
        data=b''.join(f'--{boundary}\r\nContent-Disposition: form-data; name="{k}"\r\n\r\n{v}\r\n'.encode() for k,v in {'text':text,'imageQuotes':json.dumps(quotes)}.items())+f'--{boundary}--\r\n'.encode()
        start=time.monotonic();queued=c.call('/messages',data,content_type='multipart/form-data; boundary='+boundary);rid=queued['requestId'];reply=c.wait(queued);elapsed=round(time.monotonic()-start,3)
    events=m.audit(c,rid)
    row['steps'].append({'requestId':rid,'input':text,'quotes':quotes,'seconds':elapsed,'response':ev.sanitize(reply),'events':ev.sanitize(events)});save()
    return rid,reply,events
def workflow(c,row,action,source,request=None,expected=200):
    request=request or str(uuid.uuid4());payload={'actionId':action,'sourceRequestId':source}
    if action=='MORE_OPTIONS':
        prepared=c.call('/actions/prepare',payload);payload.update(contextToken=prepared['contextToken'],confirmHistorical=False)
    queued=c.call('/actions/workflow',payload,request_id=request)
    until=time.monotonic()+180
    while time.monotonic()<until:
        state=c.call('/requests/'+queued.get('requestId',request))
        if state['state'] in ('COMPLETE','FAILED'):break
        time.sleep(.5)
    else:raise AssertionError('Workflow did not finish')
    row['steps'].append({'requestId':request,'action':action,'httpStatus':state.get('httpStatus'),'response':ev.sanitize(state.get('response')),'events':ev.sanitize(m.audit(c,request))});save()
    check(row,'workflow HTTP '+str(expected),state.get('httpStatus')==expected,state.get('response'))
    return request,state.get('response',{})
def items(row,reply,**kwargs):
    checks,products=ev.grade_items(reply,index,**kwargs)
    for result in checks:check(row,result['name'],result['status']=='PASS',result.get('actual'))
    return products
def unpaid(c,rid):
    rows=ev.own_rows('SELECT COUNT(*) n FROM agent_plan_receipts WHERE request_id=%s AND scoped_user_id=(SELECT scoped_user_id FROM storefront_journeys WHERE id=%s)',(rid,c.journey))
    return rows[0]['n']==0


def colors(c,row):
    for text in ['换一批灰色或棕色裤子。','只要长裤。','允许看过的款式，但必须是灰色或者棕色长裤。']:
        rid,reply,events=send(c,row,text)
        items(row,reply,category='BOTTOM',colors={'GRAY','BROWN'},**({'length':'FULL_LENGTH'} if text!='换一批灰色或棕色裤子。' else {}))
    sheets=[e['details'] for e in events if e['kind']=='SEARCH_SHEET_APPLIED']
    check(row,'严格颜色仍为灰OR棕，未放宽到任意颜色',bool(sheets) and {v['value'] for v in sheets[-1]['colors']}=={'GRAY','BROWN'} and all(v['requirement']=='REQUIRED' and v['matchScope']=='FAMILY' for v in sheets[-1]['colors']),sheets)
    check(row,'使用新颜色证据版本',sheets[-1].get('colorEvidenceVersion')=='catalog-primary-family-20261031-v1')
    check(row,'本轮允许看过的授权实际进入执行合同',sheets[-1].get('includeSeen') is True,sheets[-1].get('includeSeen'))
    rid,reply,events=send(c,row,'颜色不限，仍要长裤。')
    items(row,reply,category='BOTTOM',length='FULL_LENGTH')
    sheets=[e['details'] for e in events if e['kind']=='SEARCH_SHEET_APPLIED']
    check(row,'清除颜色保留长度',bool(sheets) and not sheets[-1]['colors'] and sheets[-1]['query']['shape'].get('LENGTH')=='FULL_LENGTH',sheets)
    next_id,next_reply=workflow(c,row,'MORE_OPTIONS',rid)
    items(row,next_reply,category='BOTTOM',length='FULL_LENGTH')
    sheets=[e['details'] for e in m.audit(c,next_id) if e['kind']=='SEARCH_SHEET_APPLIED']
    check(row,'按钮续接仍保留长裤和已确认重复授权',bool(sheets) and sheets[-1]['includeSeen'] is True and sheets[-1]['query']['shape'].get('LENGTH')=='FULL_LENGTH',sheets)


def strict_shade(c,row):
    rid,reply,events=send(c,row,'只接受炭灰色长裤，不要近似色或其他颜色，不接受替代。')
    check(row,'精确色号未因缺审核而偷偷放宽',not m.h.attachments(reply),m.text(reply))
    check(row,'空结果说明颜色尚未核实',any(s in m.text(reply) for s in ['颜色尚未核实','颜色资料不足','颜色还没有核实']),m.text(reply))


def quotes(c,row,role):
    consent=c.call('/journeys/'+c.journey+'/photo-consent');c.call('/journeys/'+c.journey+'/photo-consent',{'consentVersion':consent['consentVersion'],'granted':True})
    rid,reply,events=send(c,row,'独立找几件蓝色上衣，先看商品，不搭整套、不试穿。' if role=='TOP' else '独立找几条灰色长裤，先看商品，不搭整套、不试穿。')
    images=m.h.attachments(reply);check(row,'准备两件不同的同部位真实商品',len(images)>=2)
    refs=[{'requestId':rid,'role':'assistant','index':i,'eventId':0} for i in range(2)]
    original,reply,events=send(c,row,'把这一套穿到我身上。',refs)
    offered=m.actions(reply);choices=[a for a in offered if a['id'].startswith('QUOTE_CHOOSE|')]
    check(row,'歧义返回两件各自的选择按钮',len(choices)==2,offered)
    check(row,'正常待选未误标为失败重试',not any(a['id'].startswith('MESSAGE_RETRY|') for a in offered))
    check(row,'明确选择前无付费提交',unpaid(c,original) and not any(e['kind']=='QUOTED_TRYON_SUBMITTED' for e in events))
    public=c.call('/requests/'+original)
    check(row,'原始选择快照不泄露到公开progress','internalQuote' not in json.dumps(public.get('progress',{})))
    workflow(c,row,'QUOTE_CHOOSE|'+original+'|3',original,expected=409)
    with m.fixtures.test_device() as foreign_token:
        other=m.h.Client(foreign_token)
        try:
            other.start();workflow(other,row,choices[1]['id'],original,expected=409)
        finally:other.close()
    chosen,response=workflow(c,row,choices[1]['id'],original)
    events=m.audit(c,chosen)
    bindings=[e['details'] for e in events if e['kind']=='IMAGE_QUOTE_BOUND']
    expected=images[1]['selectionAction']['candidateId']
    check(row,'点图2后只绑定原图2的精确商品',len(bindings)==1 and bindings[0].get('candidate')==expected,bindings)
    check(row,'原始明确请求随选择恢复',any(e['kind']=='QUOTE_SELECTION_RESUMED' and e['details'].get('imageNumber')==2 for e in events),events[:3])
    check(row,'未上传本人照时不擅自提交付费试穿',unpaid(c,chosen))
    before=len(events)
    workflow(c,row,choices[1]['id'],original,request=chosen)
    check(row,'相同请求重放不再调用模型或执行工具',len(m.audit(c,chosen))==before)
    workflow(c,row,choices[0]['id'],original,expected=409)


save()
for name,fn in [('gray-brown-required-and-clear',colors),('precise-color-remains-strict',strict_shade),('two-pants-choice',lambda c,r:quotes(c,r,'BOTTOM')),('two-tops-choice',lambda c,r:quotes(c,r,'TOP'))]:
    row={'name':name,'checks':[],'steps':[]};report['cases'].append(row);save()
    with m.fixtures.test_device() as token:
        c=m.h.Client(token)
        try:
            c.start();row['journeyId']=c.journey;fn(c,row);row['passed']=True
        except Exception as error:row.update(passed=False,error=ev.sanitize(str(error)))
        finally:
            try:c.close()
            except Exception:pass
    save();print(name+': '+('PASS' if row['passed'] else 'FAIL '+row['error']),flush=True)
report['catalogUnchanged']=ev.freeze_catalog()==catalog;save()
raise SystemExit(not all(r['passed'] for r in report['cases']) or not report['catalogUnchanged'])
