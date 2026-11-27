CREATE TABLE fashion_external_outfit_pages (
    scoped_user_id VARCHAR(255) NOT NULL,
    recommendation_id CHAR(36) NOT NULL,
    options_json JSON NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    expires_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (scoped_user_id, recommendation_id),
    KEY idx_external_outfit_pages_expiry (expires_at)
);
