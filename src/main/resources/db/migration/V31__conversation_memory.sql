-- Opt-in context management. Raw history and long-term normalized preferences have separate lifecycles.
ALTER TABLE chat_conversations
    ADD COLUMN memory_epoch BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN memory_cleared_at TIMESTAMP(6) NULL,
    ADD COLUMN summary_revision BIGINT NOT NULL DEFAULT 0;

ALTER TABLE chat_messages
    ADD COLUMN memory_epoch BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN memory_turn_key VARCHAR(64) NULL,
    ADD COLUMN memory_status VARCHAR(16) NOT NULL DEFAULT 'COMPLETE',
    ADD UNIQUE KEY uk_chat_memory_turn_role (conversation_id, memory_epoch, memory_turn_key, role),
    ADD KEY idx_chat_memory_retention (created_at, conversation_id);

CREATE TABLE chat_context_summaries (
    conversation_id BIGINT NOT NULL PRIMARY KEY,
    memory_epoch BIGINT NOT NULL,
    revision BIGINT NOT NULL,
    covered_message_id BIGINT NOT NULL,
    oldest_source_at TIMESTAMP(6) NOT NULL,
    summary_json TEXT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT fk_chat_summary_conversation FOREIGN KEY (conversation_id)
        REFERENCES chat_conversations(id) ON DELETE CASCADE
);

-- Reuse the existing normalized preferences consumed by outfit ranking, not a competing profile table.
ALTER TABLE fashion_user_preferences
    ADD COLUMN source_message_id BIGINT NULL,
    ADD COLUMN source_expires_at TIMESTAMP(6) NULL;

-- No FK to raw messages: deletion jobs must survive deletion/expiry of their source.
CREATE TABLE chat_memory_vector_jobs (
    source_message_id BIGINT NOT NULL PRIMARY KEY,
    conversation_id BIGINT NOT NULL,
    memory_epoch BIGINT NOT NULL,
    vector_id CHAR(36) NOT NULL,
    status VARCHAR(24) NOT NULL DEFAULT 'PENDING',
    lease_token CHAR(36) NULL,
    lease_until TIMESTAMP(6) NULL,
    next_attempt_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    attempts INT NOT NULL DEFAULT 0,
    last_error_code VARCHAR(64) NULL,
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_chat_memory_vector_id (vector_id),
    KEY idx_chat_memory_vector_due (status, next_attempt_at)
);
