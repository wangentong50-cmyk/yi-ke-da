CREATE TABLE storefront_outfit_versions (
    journey_id CHAR(36) NOT NULL,
    source_request_id VARCHAR(64) NOT NULL,
    scoped_user_id VARCHAR(255) NOT NULL,
    option_json LONGTEXT NOT NULL,
    board_json LONGTEXT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (journey_id, source_request_id),
    CONSTRAINT fk_storefront_outfit_version_journey FOREIGN KEY (journey_id)
        REFERENCES storefront_journeys(id) ON DELETE CASCADE
);
