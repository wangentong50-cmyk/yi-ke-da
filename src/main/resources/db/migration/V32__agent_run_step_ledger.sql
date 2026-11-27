-- Bounded operational ledger for cross-message Agent recovery.
-- It stores lifecycle state and references only; prompts and hidden reasoning are intentionally excluded.
CREATE TABLE IF NOT EXISTS agent_runs (
    run_id CHAR(64) NOT NULL,
    external_user_id VARCHAR(255) NOT NULL,
    intent VARCHAR(64) NOT NULL DEFAULT '',
    source_scope VARCHAR(64) NOT NULL DEFAULT '',
    goal_summary VARCHAR(800) NOT NULL DEFAULT '',
    run_status VARCHAR(32) NOT NULL DEFAULT 'RUNNING',
    current_stage VARCHAR(64) NOT NULL DEFAULT 'PLANNING',
    remaining_model_requests INT NOT NULL DEFAULT 0,
    remaining_tool_rounds INT NOT NULL DEFAULT 0,
    deadline_at TIMESTAMP(6) NOT NULL,
    config_version VARCHAR(64) NOT NULL DEFAULT '',
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (run_id),
    KEY idx_agent_runs_user_updated (external_user_id, updated_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS agent_steps (
    id BIGINT NOT NULL AUTO_INCREMENT,
    run_id CHAR(64) NOT NULL,
    external_user_id VARCHAR(255) NOT NULL,
    step_id VARCHAR(128) NOT NULL,
    parent_step_id VARCHAR(128) NULL,
    role VARCHAR(32) NOT NULL DEFAULT '',
    step_status VARCHAR(32) NOT NULL DEFAULT 'RUNNING',
    candidate_refs_json TEXT NOT NULL,
    evidence_ids_json TEXT NOT NULL,
    error_code VARCHAR(128) NOT NULL DEFAULT '',
    model_requests INT NOT NULL DEFAULT 0,
    tool_rounds INT NOT NULL DEFAULT 0,
    started_at TIMESTAMP(6) NOT NULL,
    completed_at TIMESTAMP(6) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uk_agent_steps_run_step (run_id, step_id),
    KEY idx_agent_steps_user_created (external_user_id, created_at DESC),
    CONSTRAINT fk_agent_steps_run FOREIGN KEY (run_id) REFERENCES agent_runs(run_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
