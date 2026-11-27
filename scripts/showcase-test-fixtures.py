"""Provision a separate local test terminal; never revoke an existing customer's terminal.

Only activation token hashes are stored. Raw tokens remain in the local test process.
The terminal is soft-revoked after the probe; evidence/journeys remain auditable.
"""
import contextlib, hashlib, importlib.util, pathlib, secrets, uuid

ROOT=pathlib.Path(__file__).resolve().parents[1]
spec=importlib.util.spec_from_file_location('showcase_fixture_db',ROOT/'scripts/fashion-evaluation-workbench.py')
database_module=importlib.util.module_from_spec(spec);spec.loader.exec_module(database_module)

@contextlib.contextmanager
def test_device():
    token=secrets.token_urlsafe(36);device=str(uuid.uuid4());code='showcase-probe-'+uuid.uuid4().hex
    with database_module.database() as db,db.cursor() as cur:
        cur.execute('SELECT store_id FROM storefront_devices WHERE activation_token_hash=%s AND status=%s',
            (hashlib.sha256(b'auto-board-live-probe-token-20260930').hexdigest(),'ACTIVE'))
        store=cur.fetchone()
        if not store:raise RuntimeError('The pre-provisioned local validation store is unavailable')
        cur.execute('''INSERT INTO storefront_devices(id,store_id,device_code,display_name,activation_token_hash,status,created_at,updated_at)
            VALUES(%s,%s,%s,%s,%s,'ACTIVE',CURRENT_TIMESTAMP(6),CURRENT_TIMESTAMP(6))''',
            (device,store['store_id'],code,'Showcase isolated test terminal',hashlib.sha256(token.encode()).hexdigest()))
        db.commit()
    try:yield token
    finally:
        with database_module.database() as db,db.cursor() as cur:
            cur.execute("UPDATE storefront_devices SET status='REVOKED',updated_at=CURRENT_TIMESTAMP(6) WHERE id=%s AND device_code=%s",(device,code))
            db.commit()
