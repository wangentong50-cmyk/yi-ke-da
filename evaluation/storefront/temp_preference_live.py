"""Real isolated member test: a one-session exclusion must not become durable."""
import importlib.util
import json
import pathlib
import secrets
import uuid
from datetime import datetime,timezone
from preference_oracle import new_journey_checks

ROOT=pathlib.Path(__file__).resolve().parents[2]
spec=importlib.util.spec_from_file_location('ev',pathlib.Path(__file__).with_name('run.py'))
ev=importlib.util.module_from_spec(spec);spec.loader.exec_module(ev)
m=ev.live
OUT=ROOT/'target/storefront-eval-20261101/temp-preference'/datetime.now().strftime('%Y%m%d-%H%M%S')


def main():
    OUT.mkdir(parents=True,exist_ok=True)
    row={'caseId':'PREF-03','status':'RUNNING','steps':[],'checks':[],'unassessed':[]}
    report={'runtime':json.loads((ROOT/'target/runtime/preview-8092.metadata.json').read_text('utf-8-sig')),'cases':[row]}
    catalog=ev.freeze_catalog();index=ev.catalog_index(catalog);ev.dump(OUT/'catalog.json',catalog)
    def save():ev.dump(OUT/'results.json',ev.sanitize(report))
    def check(name,condition,actual=None):row['checks'].append(ev.assertion(name,condition,ev.sanitize(actual)));save()
    def send(client,text):
        rid,reply,seconds=m.send(client,text_value=text)
        events=m.audit(client,rid);row['steps'].append({'requestId':rid,'input':text,'response':ev.sanitize(reply),'events':ev.sanitize(events),'seconds':seconds});save()
        return reply,events
    try:
        with m.fixtures.test_device() as token:
            c=m.h.Client(token);login='eval_'+uuid.uuid4().hex[:16];password=secrets.token_urlsafe(24)
            try:
                c.start();c.set_session(c.call('/members/register',{'loginName':login,'password':password,'displayName':'评测隔离账号'}))
                before=c.call('/preferences')['preferences']
                send(c,'仅这次找衬衫不要黑色，不要保存成长期偏好。')
                after=c.call('/preferences')['preferences'];check('临时条件没有新增长期偏好',after==before,after)
                reply,events=send(c,'继续找衬衫，前面的条件不变，不试穿。')
                checks,products=ev.grade_items(reply,index,category='TOP');row['checks']+=checks
                row['unassessed'] += [x['actual'] for x in checks if x['status']=='UNASSESSED']
                if products:
                    check('本次续接保持衬衫类别',all(p['sub_category_code']=='SHIRT' for p in products),[p['sub_category_code'] for p in products])
                    check('本次续接排除黑色主色',all(p['color_primary']!='BLACK' for p in products),[p['color_primary'] for p in products])
                else:row['unassessed'].append('本次续接没有可独立校验的商品。')
                c.close();c.csrf='';c.set_session(c.call('/members/login',{'loginName':login,'password':password}))
                check('新旅程长期偏好没有增加临时排除',c.call('/preferences')['preferences']==before)
                new,_=send(c,'这是新的旅程，独立找黑色衬衫，不沿用上次临时条件。')
                checks,products=ev.grade_items(new,index,category='TOP');row['checks']+=checks
                row['unassessed'] += [x['actual'] for x in checks if x['status']=='UNASSESSED']
                if products:row['checks']+=new_journey_checks(m.h.attachments(new),products)
                else:row['unassessed'].append('新旅程黑色衬衫未交付；缺独立有货真值，不认定通过或失败。')
                row['status']=ev.status(row)
            finally:
                try:c.close()
                except Exception:pass
    except Exception as error:row.update(status='ERROR_EXECUTION',error=ev.sanitize(str(error))[:1000])
    report['finishedAt']=datetime.now(timezone.utc).isoformat();save();print('PREF-03: '+row['status'],flush=True)


if __name__=='__main__':main()
