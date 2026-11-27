-- Durable guest identity for the web channel. The browser holds only an opaque, HttpOnly token;
-- MySQL stores its hash and the scoped Agent identity so an app restart does not create a new guest.
CREATE TABLE local_chat_sessions (
    session_key_hash CHAR(64) NOT NULL,
    scoped_user_id VARCHAR(255) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    last_seen_at TIMESTAMP(6) NOT NULL,
    expires_at TIMESTAMP(6) NOT NULL,
    revoked_at TIMESTAMP(6) NULL,
    PRIMARY KEY (session_key_hash),
    UNIQUE KEY uk_local_chat_sessions_user (scoped_user_id),
    KEY idx_local_chat_sessions_expiry (expires_at, revoked_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
