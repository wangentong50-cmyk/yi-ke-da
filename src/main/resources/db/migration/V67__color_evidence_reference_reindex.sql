-- The versioned color taxonomy and accepted source evidence are part of reference document identity.
-- Requeue existing jobs; generation fencing prevents an old in-flight writer completing the new generation.
UPDATE fashion_reference_semantic_index_jobs
SET operation='UPSERT', status='PENDING', attempts=0, generation=generation+1,
    lease_until=NULL, next_attempt_at=CURRENT_TIMESTAMP,
    failure_summary='', content_hash=''
WHERE reference_look_id IN (SELECT id FROM fashion_reference_looks WHERE reference_status='ACTIVE');
