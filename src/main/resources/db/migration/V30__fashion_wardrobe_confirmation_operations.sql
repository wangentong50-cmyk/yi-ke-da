-- Durable success receipts make final wardrobe confirmation safe to replay after an LLM timeout.
-- This table intentionally keeps a logical candidate reference without a foreign key: candidates are temporary
-- workflow state and may be cleaned up after confirmation.
CREATE TABLE IF NOT EXISTS fashion_wardrobe_confirmation_operations (
    operation_id CHAR(64) NOT NULL,
    app_user_id BIGINT NOT NULL,
    instance_id CHAR(36) NULL,
    candidate_id CHAR(36) NOT NULL,
    selected_version INT NOT NULL DEFAULT 0,
    selected_asset_version_id BIGINT NOT NULL,
    wardrobe_item_id BIGINT NOT NULL,
    result_summary TEXT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    completed_at TIMESTAMP NOT NULL,
    PRIMARY KEY (operation_id),
    UNIQUE KEY uk_fashion_confirmation_user_candidate (app_user_id, candidate_id),
    KEY idx_fashion_confirmation_user_created (app_user_id, created_at DESC),
    CONSTRAINT fk_fashion_confirmation_user
        FOREIGN KEY (app_user_id) REFERENCES app_users(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
