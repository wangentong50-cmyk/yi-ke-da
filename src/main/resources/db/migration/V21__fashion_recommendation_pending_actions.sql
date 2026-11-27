CREATE TABLE IF NOT EXISTS fashion_recommendation_pending_actions (
    id CHAR(36) NOT NULL,
    app_user_id BIGINT NOT NULL,
    instance_id CHAR(36) NULL,
    recommendation_run_id CHAR(36) NOT NULL,
    action_status VARCHAR(32) NOT NULL,
    selected_option_id CHAR(36) NULL,
    selected_option_rank TINYINT UNSIGNED NULL,
    selected_item_ids_json JSON NOT NULL,
    source_scope VARCHAR(32) NOT NULL DEFAULT 'PERSONAL_WARDROBE',
    expires_at TIMESTAMP(6) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    KEY idx_fashion_pending_user_status (app_user_id, action_status, updated_at DESC),
    KEY idx_fashion_pending_expiry (expires_at),
    CONSTRAINT fk_fashion_pending_user
        FOREIGN KEY (app_user_id) REFERENCES app_users(id) ON DELETE CASCADE,
    CONSTRAINT fk_fashion_pending_instance
        FOREIGN KEY (instance_id) REFERENCES bot_instances(id) ON DELETE SET NULL,
    CONSTRAINT fk_fashion_pending_run
        FOREIGN KEY (recommendation_run_id) REFERENCES fashion_outfit_recommendation_runs(id) ON DELETE CASCADE,
    CONSTRAINT chk_fashion_pending_status
        CHECK (action_status IN ('AWAITING_OPTION_SELECTION', 'AWAITING_TRY_ON_CONFIRMATION',
            'TRY_ON_CONFIRMED', 'TRY_ON_RUNNING', 'COMPLETED', 'CANCELLED', 'EXPIRED')),
    CONSTRAINT chk_fashion_pending_rank
        CHECK (selected_option_rank IS NULL OR selected_option_rank BETWEEN 1 AND 3),
    CONSTRAINT chk_fashion_pending_source
        CHECK (source_scope = 'PERSONAL_WARDROBE')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
