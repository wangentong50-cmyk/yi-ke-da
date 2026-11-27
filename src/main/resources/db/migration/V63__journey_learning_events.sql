CREATE TABLE storefront_learning_events (
    event_id VARCHAR(64) NOT NULL,
    journey_id CHAR(36) NOT NULL,
    scoped_user_id VARCHAR(255) NOT NULL,
    candidate_code VARCHAR(255) NOT NULL,
    event_kind VARCHAR(24) NOT NULL,
    strength VARCHAR(16) NOT NULL,
    saved_long_term BOOLEAN NOT NULL DEFAULT FALSE,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    facts_json JSON NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (journey_id, event_id),
    INDEX idx_learning_journey (journey_id, scoped_user_id, active, created_at),
    INDEX idx_learning_member (scoped_user_id, saved_long_term, active, created_at),
    CONSTRAINT fk_learning_journey FOREIGN KEY (journey_id) REFERENCES storefront_journeys(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
