-- Add bounded, resumable state to the Agent run ledger.
-- This is operational metadata only; it is not a business-success receipt and
-- must never be used as authorization to replay a write tool.
ALTER TABLE agent_runs
    ADD COLUMN request_id VARCHAR(128) NULL AFTER config_version,
    ADD COLUMN task_version INT NOT NULL DEFAULT 1 AFTER request_id,
    ADD COLUMN pending_action VARCHAR(64) NOT NULL DEFAULT '' AFTER task_version,
    ADD COLUMN target_refs_json TEXT NULL AFTER pending_action,
    ADD COLUMN confirmation_expires_at TIMESTAMP(6) NULL AFTER target_refs_json;

CREATE INDEX idx_agent_runs_user_status_updated
    ON agent_runs (external_user_id, run_status, updated_at DESC);
