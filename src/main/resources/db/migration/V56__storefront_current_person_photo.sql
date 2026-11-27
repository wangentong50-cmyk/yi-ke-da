CREATE TABLE storefront_current_person_photo (
    journey_id CHAR(36) NOT NULL,
    scoped_user_id VARCHAR(255) NOT NULL,
    request_id VARCHAR(64) NOT NULL,
    timeline_asset_id VARCHAR(128) NOT NULL,
    timeline_asset_version INT NOT NULL,
    content_hash VARCHAR(64) NOT NULL,
    person_template_id VARCHAR(36) NULL,
    quality_status VARCHAR(32) NOT NULL,
    guidance VARCHAR(512) NOT NULL DEFAULT '',
    expires_at TIMESTAMP(6) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (journey_id),
    CONSTRAINT fk_storefront_current_photo_journey FOREIGN KEY (journey_id)
        REFERENCES storefront_journeys(id) ON DELETE CASCADE
);
