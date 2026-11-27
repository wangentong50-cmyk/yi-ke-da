CREATE TABLE storefront_candidate_feedback (
    journey_id CHAR(36) NOT NULL,
    feedback_id VARCHAR(64) NOT NULL,
    scoped_user_id VARCHAR(255) NOT NULL,
    candidate_code VARCHAR(255) NOT NULL,
    action_json LONGTEXT NOT NULL,
    reasons_json LONGTEXT NOT NULL,
    preferences_json LONGTEXT NOT NULL,
    original_batch_json LONGTEXT NOT NULL,
    replacement_batch_json LONGTEXT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    saved_long_term BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (journey_id, feedback_id),
    KEY ix_storefront_feedback_scope (scoped_user_id, journey_id, status),
    CONSTRAINT fk_storefront_feedback_journey FOREIGN KEY (journey_id)
        REFERENCES storefront_journeys(id) ON DELETE CASCADE
);
