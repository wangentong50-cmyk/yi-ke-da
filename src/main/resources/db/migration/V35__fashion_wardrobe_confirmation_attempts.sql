-- Restart-safe lookup hints for confirmation requests.
-- This table is not a success ledger and never proves that a write committed.
CREATE TABLE IF NOT EXISTS fashion_wardrobe_confirmation_attempts (
    operation_id CHAR(64) NOT NULL,
    app_user_id BIGINT NOT NULL,
    instance_id CHAR(36) NULL,
    candidate_id CHAR(36) NOT NULL,
    requested_version INT NULL,
    attempt_status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (operation_id),
    KEY idx_fashion_confirmation_attempt_user_created (app_user_id, created_at DESC),
    CONSTRAINT fk_fashion_confirmation_attempt_user
        FOREIGN KEY (app_user_id) REFERENCES app_users(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
