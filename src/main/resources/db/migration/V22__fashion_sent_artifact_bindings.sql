CREATE TABLE IF NOT EXISTS fashion_sent_artifact_bindings (
    id CHAR(36) NOT NULL,
    app_user_id BIGINT NOT NULL,
    instance_id CHAR(36) NULL,
    source_scope VARCHAR(32) NOT NULL,
    candidate_code VARCHAR(128) NOT NULL,
    look_reference_code VARCHAR(128) NOT NULL DEFAULT '',
    look_id BIGINT NOT NULL DEFAULT 0,
    source_item_index INT NOT NULL DEFAULT 0,
    image_sha256 CHAR(64) NOT NULL,
    image_asset_id VARCHAR(128) NOT NULL DEFAULT '',
    image_asset_version INT NOT NULL DEFAULT 0,
    display_rank TINYINT UNSIGNED NOT NULL DEFAULT 1,
    sent_at TIMESTAMP(6) NOT NULL,
    expires_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (id),
    KEY idx_fashion_sent_binding_lookup (app_user_id, image_sha256, expires_at),
    KEY idx_fashion_sent_binding_expiry (expires_at),
    CONSTRAINT fk_fashion_sent_binding_user
        FOREIGN KEY (app_user_id) REFERENCES app_users(id) ON DELETE CASCADE,
    CONSTRAINT fk_fashion_sent_binding_instance
        FOREIGN KEY (instance_id) REFERENCES bot_instances(id) ON DELETE SET NULL,
    CONSTRAINT chk_fashion_sent_binding_scope
        CHECK (source_scope = 'EXTERNAL_CANDIDATE'),
    CONSTRAINT chk_fashion_sent_binding_rank
        CHECK (display_rank BETWEEN 1 AND 12)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
