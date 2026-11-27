CREATE TABLE outfit_image_provenance (
    task_id VARCHAR(64) NOT NULL,
    scoped_user_id VARCHAR(255) NOT NULL,
    journey_id VARCHAR(64) NOT NULL,
    source_request_id VARCHAR(64) NOT NULL,
    option_json LONGTEXT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    expires_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (task_id, scoped_user_id),
    KEY idx_outfit_image_provenance_expiry (expires_at)
);
