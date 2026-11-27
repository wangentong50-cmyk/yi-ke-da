-- Durable, replayable browser notifications for asynchronous image and workflow tasks.
-- Event rows contain references only; image bytes stay in the configured asset store.
CREATE TABLE local_chat_events (
    id BIGINT NOT NULL AUTO_INCREMENT,
    event_key CHAR(64) NOT NULL,
    scoped_user_id VARCHAR(191) NOT NULL,
    event_type VARCHAR(32) NOT NULL,
    task_id VARCHAR(191) NOT NULL,
    text_content VARCHAR(4000) NOT NULL,
    asset_id VARCHAR(128) NOT NULL DEFAULT '',
    asset_version INT NOT NULL DEFAULT 0,
    created_at TIMESTAMP(6) NOT NULL,
    expires_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_local_chat_events_event_key (event_key),
    KEY idx_local_chat_events_user_cursor (scoped_user_id, id),
    KEY idx_local_chat_events_expiry (expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
