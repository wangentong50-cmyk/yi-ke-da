CREATE TABLE IF NOT EXISTS fashion_garment_anchors (
    id CHAR(36) NOT NULL,
    app_user_id BIGINT NOT NULL,
    instance_id CHAR(36) NULL,
    source_scope VARCHAR(32) NOT NULL,
    state VARCHAR(32) NOT NULL,
    wardrobe_item_id BIGINT NULL,
    candidate_code VARCHAR(128) NOT NULL DEFAULT '',
    display_name VARCHAR(255) NOT NULL DEFAULT '',
    garment_role VARCHAR(32) NOT NULL DEFAULT '',
    category_code VARCHAR(64) NOT NULL DEFAULT '',
    color_primary VARCHAR(64) NOT NULL DEFAULT '',
    asset_owner VARCHAR(255) NOT NULL DEFAULT '',
    asset_id VARCHAR(128) NOT NULL DEFAULT '',
    asset_version INT NOT NULL DEFAULT 0,
    image_sha256 CHAR(64) NOT NULL DEFAULT '',
    selected_at TIMESTAMP(6) NOT NULL,
    expires_at TIMESTAMP(6) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    KEY idx_fashion_garment_anchor_latest (app_user_id, state, updated_at DESC),
    KEY idx_fashion_garment_anchor_expiry (expires_at),
    CONSTRAINT fk_fashion_garment_anchor_user
        FOREIGN KEY (app_user_id) REFERENCES app_users(id) ON DELETE CASCADE,
    CONSTRAINT fk_fashion_garment_anchor_instance
        FOREIGN KEY (instance_id) REFERENCES bot_instances(id) ON DELETE SET NULL,
    CONSTRAINT fk_fashion_garment_anchor_wardrobe
        FOREIGN KEY (wardrobe_item_id) REFERENCES fashion_wardrobe_items(id) ON DELETE SET NULL,
    CONSTRAINT chk_fashion_garment_anchor_scope
        CHECK (source_scope IN ('PERSONAL_WARDROBE', 'EXTERNAL_CANDIDATE')),
    CONSTRAINT chk_fashion_garment_anchor_state
        CHECK (state IN ('SELECTED', 'CANCELLED', 'EXPIRED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
