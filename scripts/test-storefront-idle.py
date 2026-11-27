"""Actual HTTP idle-boundary probe. Only the newly provisioned test terminal's rows are changed."""
import importlib.util,json,pathlib,sys,time,uuid
ROOT=pathlib.Path(__file__).resolve().parents[1]
sys.stdout.reconfigure(encoding='utf-8')
def module(name,file):
    spec=importlib.util.spec_from_file_location(name,ROOT/'scripts'/file)
    result=importlib.util.module_from_spec(spec);spec.loader.exec_module(result);return result
h=module('idle_http','test-storefront-feedback.py');f=module('idle_fixture','showcase-test-fixtures.py')
report={'checks':{},'customerSessionsModified':False,'runtime':json.loads((ROOT/'target/runtime/preview-8092.metadata.json').read_text(encoding='utf-8-sig'))['JarSha256']}
out=ROOT/'target/storefront-idle-http.json'
def note(name,**facts):
    report['checks'][name]={'pass':True,**facts};print(name+'=PASS',flush=True)
def row(c):
    with f.database_module.database() as db,db.cursor() as cur:
        cur.execute('''SELECT j.id,j.started_at,j.last_activity_at,j.expires_at,j.ended_at,j.end_reason,
            s.last_seen_at,s.expires_at session_expires_at,s.revoked_at,
            TIMESTAMPDIFF(SECOND,CURRENT_TIMESTAMP(6),j.expires_at) journey_remaining,
            TIMESTAMPDIFF(SECOND,CURRENT_TIMESTAMP(6),s.expires_at) session_remaining
            FROM storefront_journeys j JOIN storefront_sessions s ON s.journey_id=j.id
            JOIN storefront_devices d ON d.id=j.device_id WHERE j.id=%s AND d.device_code LIKE 'showcase-probe-%%' ''',(c.journey,))
        result=cur.fetchone();assert result,'Not an owned test terminal';return result
def owned(c,sql,params=()):
    row(c)
    with f.database_module.database() as db,db.cursor() as cur:
        cur.execute(sql,params+(c.journey,));db.commit()
def expect_error(c,path,body,status):
    try:c.call(path,body)
    except AssertionError as error:assert f'HTTP {status}' in str(error),str(error)
    else:raise AssertionError('Expected rejection: '+path)
fake=None
try:
    with f.test_device() as token:
        c=h.Client(token)
        try:
            c.start(member=True);report['memberJourney']=c.journey
            before=row(c);c.call('/session');c.call('/events?after=0');after=row(c)
            assert before['expires_at']==after['expires_at'] and before['session_expires_at']==after['session_expires_at']
            assert before['last_seen_at']==after['last_seen_at']
            note('read_and_event_polling_do_not_renew')
            owned(c,"UPDATE storefront_journeys SET started_at=DATE_SUB(CURRENT_TIMESTAMP(6),INTERVAL 60 MINUTE),last_activity_at=DATE_SUB(CURRENT_TIMESTAMP(6),INTERVAL 44 MINUTE),expires_at=DATE_ADD(CURRENT_TIMESTAMP(6),INTERVAL 1 MINUTE) WHERE id=%s")
            owned(c,"UPDATE storefront_sessions SET expires_at=DATE_ADD(CURRENT_TIMESTAMP(6),INTERVAL 1 MINUTE) WHERE journey_id=%s")
            view=c.call('/sessions/activity',{'journeyId':c.journey,'processing':False});renewed=row(c)
            assert view['journeyId']==c.journey and renewed['journey_remaining']>=2695 and renewed['session_remaining']>=28795
            cookie=next(v for v in c.jar if v.name=='YKD_STOREFRONT_SESSION')
            assert cookie.expires-time.time()>28790
            note('activity_and_cookie_slide_without_creating_new_journey',journeyRemaining=renewed['journey_remaining'],sessionRemaining=renewed['session_remaining'])
            expect_error(c,'/sessions/idle-expire',{'journeyId':c.journey},409)
            assert c.call('/session')['authenticated']
            note('idle_expiration_cannot_end_an_active_customer')
            before=row(c);c.call('/sessions/activity',{'journeyId':c.journey,'processing':True});after=row(c)
            assert before['expires_at']==after['expires_at'] and before['last_seen_at']==after['last_seen_at']
            note('busy_without_pending_work_does_not_keep_screen_alive')
            fake=str(uuid.uuid4())
            owned(c,"INSERT INTO storefront_web_request(request_id,request_kind,request_hash,status,payload_json,lease_owner,lease_until,journey_id) VALUES(%s,'IDLE_PROBE',%s,'RUNNING','{}',%s,DATE_ADD(CURRENT_TIMESTAMP(6),INTERVAL 5 MINUTE),%s)",(fake,'0'*64,str(uuid.uuid4())))
            owned(c,"UPDATE storefront_journeys SET expires_at=DATE_ADD(CURRENT_TIMESTAMP(6),INTERVAL 1 MINUTE) WHERE id=%s")
            c.call('/sessions/activity',{'journeyId':c.journey,'processing':True})
            assert row(c)['journey_remaining']>=2695
            note('verified_running_operation_protects_waiting_customer')
            owned(c,"DELETE FROM storefront_web_request WHERE request_id=%s AND journey_id=%s",(fake,));fake=None
            owned(c,"UPDATE storefront_journeys SET expires_at=DATE_SUB(CURRENT_TIMESTAMP(6),INTERVAL 1 SECOND) WHERE id=%s")
            assert not c.call('/session')['authenticated']
            expect_error(c,'/sessions/activity',{'journeyId':c.journey,'processing':False},401)
            c.call('/sessions/idle-expire',{'journeyId':c.journey})
            ended=row(c);assert ended['revoked_at'] and ended['ended_at'] and ended['end_reason']=='IDLE_TIMEOUT'
            assert not c.call('/session')['authenticated']
            note('actual_idle_expiration_revokes_and_never_revives',reason=ended['end_reason'])
            old=c.journey;c.start();report['guestJourney']=c.journey
            expect_error(c,'/sessions/idle-expire',{'journeyId':old},409)
            expect_error(c,'/sessions/activity',{'journeyId':old,'processing':False},409)
            assert c.call('/session')['journeyId']==c.journey
            note('old_tab_cannot_renew_or_end_the_next_customer')
            owned(c,"UPDATE storefront_sessions SET expires_at=DATE_ADD(CURRENT_TIMESTAMP(6),INTERVAL 1 MINUTE) WHERE journey_id=%s")
            c.call('/sessions/activity',{'journeyId':c.journey,'processing':False});guest=row(c)
            assert guest['session_remaining']>=1795
            note('guest_cookie_and_session_are_also_renewed',sessionRemaining=guest['session_remaining'])
        finally:
            if fake:owned(c,"DELETE FROM storefront_web_request WHERE request_id=%s AND journey_id=%s",(fake,))
            c.close()
    report['status']='PASS'
except BaseException as error:
    report['status']='FAILED';report['error']=str(error);raise
finally:out.write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8')
