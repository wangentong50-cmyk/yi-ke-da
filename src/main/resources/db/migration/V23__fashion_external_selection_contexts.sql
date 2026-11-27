CREATE TABLE IF NOT EXISTS fashion_external_selection_contexts (
    id CHAR(36) NOT NULL,
    app_user_id BIGINT NOT NULL,
    instance_id CHAR(36) NULL,
    source_scope VARCHAR(32) NOT NULL,
    state VARCHAR(32) NOT NULL,
    anchor_candidate_code VARCHAR(128) NOT NULL,
    anchor_look_reference_code VARCHAR(128) NOT NULL DEFAULT '',
    anchor_look_id BIGINT NOT NULL DEFAULT 0,
    anchor_source_item_index INT NOT NULL DEFAULT 0,
    anchor_image_sha256 CHAR(64) NOT NULL,
    anchor_image_asset_id VARCHAR(128) NOT NULL DEFAULT '',
    anchor_image_asset_version INT NOT NULL DEFAULT 0,
    selected_at TIMESTAMP(6) NOT NULL,
    expires_at TIMESTAMP(6) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    KEY idx_fashion_external_selection_latest (app_user_id, source_scope, state, updated_at DESC),
    KEY idx_fashion_external_selection_expiry (expires_at),
    CONSTRAINT fk_fashion_external_selection_user
        FOREIGN KEY (app_user_id) REFERENCES app_users(id) ON DELETE CASCADE,
    CONSTRAINT fk_fashion_external_selection_instance
        FOREIGN KEY (instance_id) REFERENCES bot_instances(id) ON DELETE SET NULL,
    CONSTRAINT chk_fashion_external_selection_scope
        CHECK (source_scope = 'EXTERNAL_CANDIDATE'),
    CONSTRAINT chk_fashion_external_selection_state
        CHECK (state IN ('ANCHOR_SELECTED', 'CANCELLED', 'EXPIRED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
