"""Disposable member feedback identity probe; no customer data or try-on."""
import importlib.util
import json
import uuid
from datetime import datetime, timezone
from pathlib import Path

here=Path(__file__).resolve().parent
spec=importlib.util.spec_from_file_location('ev',here/'run.py')
ev=importlib.util.module_from_spec(spec);spec.loader.exec_module(ev)
m=ev.live
out=ev.ROOT/'target/storefront-eval-20261101/feedback'/datetime.now().strftime('%Y%m%d-%H%M%S')
out.mkdir(parents=True)
row={'caseId':'PREF-05','status':'RUNNING','checks':[],'unassessed':[], 'executionMode':'REAL_STOREFRONT_HTTP'}
runtime=json.loads((ev.ROOT/'target/runtime/preview-8092.metadata.json').read_text(encoding='utf-8-sig'))
def check(name,value,actual=None):
    row['checks'].append(ev.assertion(name,value,actual))
    if not value:raise AssertionError(name)
try:
    with m.fixtures.test_device() as token:
        c=m.h.Client(token)
        try:
            c.start(member=True)
            row['journeyId']=c.journey
            before=c.call('/preferences').get('preferences',[])
            initial=c.message('TOPS'); cards=m.h.attachments(initial)
            check('有两件独立候选',len(cards)>=2)
            first,second=cards[0]['selectionAction'],cards[1]['selectionAction']
            check('两件候选身份不同',first.get('candidateId')!=second.get('candidateId'))
            # The UI sends plain dislike with no selected reasons; a COLOR
            # reason has different, explicitly chosen preference semantics.
            changed=c.wait(c.call('/candidate-feedback',{'mode':'DISLIKE','action':first,'reasons':[]},request_id=str(uuid.uuid4())))
            change_ids=m.h.codes(changed)
            check('不喜欢只替换第1件且第2件仍在',len(change_ids)>=2 and change_ids[0]!=first.get('candidateId') and change_ids[1]==second.get('candidateId'),change_ids)
            # Like uses learning-events, not candidate-feedback. Reacquire the
            # current card handle from the updated batch just as the UI does.
            refreshed=m.h.attachments(changed)[1]['selectionAction']
            liked=c.call('/learning-events',{'kind':'LIKE','action':refreshed},request_id=str(uuid.uuid4()))
            check('喜欢记录针对当前第2件被受理',liked.get('recorded') is True,liked)
            row['afterFeedbackPreferences']=ev.sanitize(c.call('/preferences').get('preferences',[]))
            row['beforePreferences']=ev.sanitize(before)
            row['context']=ev.sanitize(c.call('/recommendation-context'))
            row['secondAction']=ev.sanitize(refreshed)
            # Preserve observed profile details; whether arbitrary profile rows
            # constitute an overbroad global exclusion needs a separate oracle.
            check('普通不喜欢和喜欢没有创建长期颜色偏好',row['afterFeedbackPreferences']==row['beforePreferences'],row['afterFeedbackPreferences'])
            next_reply=c.workflow('MORE_OPTIONS')
            next_codes=m.h.codes(next_reply)
            row['moreOptionsResponse']=ev.sanitize(next_reply)
            if not next_codes:
                row['unassessed'].append('换批未返回候选；尚未独立核对目录是否有可用未看商品。')
            else:
                check('换批没有混入第1件被拒商品',first.get('candidateId') not in next_codes,next_codes)
            after_switch=c.call('/preferences').get('preferences',[])
            check('换批后不凭一次普通反馈添加长期颜色偏好',after_switch==before,ev.sanitize(after_switch))
            row['status']='PARTIAL' if row['unassessed'] else 'PASS'
        finally:
            try:c.close()
            except Exception:pass
except Exception as exc:
    row['status']='FAIL' if isinstance(exc,AssertionError) else 'ERROR_EXECUTION'
    row['error']=ev.sanitize(str(exc))[:1200]
report={'createdAt':datetime.now(timezone.utc).isoformat(),'runtime':runtime,'cases':[row]}
ev.dump(out/'results.json',ev.sanitize(report))
print(row['status'],row.get('error',''),str(out),flush=True)
