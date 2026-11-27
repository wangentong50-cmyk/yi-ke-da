CREATE TABLE IF NOT EXISTS temporary_image_buffer_assets (
    external_user_id VARCHAR(255) NOT NULL,
    asset_id VARCHAR(64) NOT NULL,
    version INT NOT NULL,
    expires_at TIMESTAMP NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (external_user_id, asset_id, version),
    KEY idx_temporary_image_buffer_expiry (expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
