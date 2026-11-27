-- Durable summary rebuild queue. It stores coordinates and leases, never raw chat text.
CREATE TABLE chat_memory_summary_jobs (
    conversation_id BIGINT NOT NULL PRIMARY KEY,
    external_user_id VARCHAR(255) NOT NULL,
    memory_epoch BIGINT NOT NULL,
    user_message_id BIGINT NOT NULL,
    memory_turn_key VARCHAR(64) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    lease_token CHAR(36) NULL,
    lease_until TIMESTAMP(6) NULL,
    next_attempt_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    attempts INT NOT NULL DEFAULT 0,
    last_error_code VARCHAR(64) NULL,
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    KEY idx_chat_memory_summary_due (status, next_attempt_at),
    KEY idx_chat_memory_summary_owner (external_user_id),
    CONSTRAINT fk_chat_summary_job_conversation FOREIGN KEY (conversation_id)
        REFERENCES chat_conversations(id) ON DELETE CASCADE
);
