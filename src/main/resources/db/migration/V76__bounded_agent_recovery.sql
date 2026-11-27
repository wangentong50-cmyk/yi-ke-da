CREATE TABLE agent_request_recovery (
 journey_id VARCHAR(100) NOT NULL,
 scoped_user_id VARCHAR(190) NOT NULL,
 request_id VARCHAR(160) NOT NULL,
 repair_count INT NOT NULL DEFAULT 0,
 replan_count INT NOT NULL DEFAULT 0,
 model_calls INT NOT NULL DEFAULT 0,
 tool_rounds INT NOT NULL DEFAULT 0,
 deadline_at TIMESTAMP(6) NOT NULL,
 fingerprints_json LONGTEXT NOT NULL DEFAULT ('[]'),
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
 PRIMARY KEY(journey_id,request_id), KEY recovery_owner(scoped_user_id,updated_at)
);
CREATE TABLE photo_color_review_runs (
 review_key CHAR(64) NOT NULL PRIMARY KEY,
 scoped_user_id VARCHAR(190) NOT NULL,
 asset_id VARCHAR(100) NOT NULL,
 asset_version INT NOT NULL,
 source_sha256 CHAR(64) NOT NULL,
 policy_version VARCHAR(100) NOT NULL,
 input_hash CHAR(64) NOT NULL,
 model_calls INT NOT NULL DEFAULT 0,
 result_json LONGTEXT NULL,
 lease_owner CHAR(36) NULL,
 lease_until TIMESTAMP(6) NULL,
 expires_at TIMESTAMP(6) NOT NULL,
 updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
 KEY photo_review_owner(scoped_user_id,asset_id,asset_version),KEY photo_review_expiry(expires_at)
);
