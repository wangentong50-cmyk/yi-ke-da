-- Independent of the cost ledger: task receipts are required even in the local showcase.
-- Payload contains pinned asset IDs, hashes and safe status summaries, never image pixels or API keys.
CREATE TABLE IF NOT EXISTS image_channel_jobs (
    job_id CHAR(64) NOT NULL,
    scoped_user_id VARCHAR(255) NOT NULL,
    parent_task_id VARCHAR(64) NOT NULL DEFAULT '',
    state VARCHAR(24) NOT NULL DEFAULT 'RUNNING',
    payload_json JSON NOT NULL,
    revision BIGINT NOT NULL DEFAULT 0,
    lease_owner VARCHAR(64) NOT NULL DEFAULT '',
    lease_until TIMESTAMP(6) NULL,
    expires_at TIMESTAMP(6) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY(job_id),
    KEY idx_image_channel_recovery(state,lease_until,expires_at),
    KEY idx_image_channel_parent(scoped_user_id,parent_task_id),
    CONSTRAINT chk_image_channel_state CHECK(state IN ('RUNNING','UNKNOWN','SUCCEEDED','FAILED','STALE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
