CREATE TABLE fashion_visual_guide_state (
    journey_id VARCHAR(36) NOT NULL PRIMARY KEY,
    scoped_user_id VARCHAR(190) NOT NULL,
    request_version VARCHAR(36) NOT NULL,
    state_json LONGTEXT NOT NULL,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
);
CREATE TABLE fashion_visual_memory_state (
    scoped_user_id VARCHAR(190) NOT NULL,
    preference_key VARCHAR(240) NOT NULL,
    status VARCHAR(24) NOT NULL,
    exceptions_json LONGTEXT NOT NULL,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY(scoped_user_id, preference_key)
);
CREATE TABLE fashion_visual_memory_events (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    journey_id VARCHAR(36) NOT NULL,
    request_id VARCHAR(36) NOT NULL,
    scoped_user_id VARCHAR(190) NOT NULL,
    preference_key VARCHAR(240) NOT NULL,
    previous_json LONGTEXT NOT NULL,
    next_json LONGTEXT NOT NULL,
    evidence_text TEXT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY visual_memory_event_once(journey_id,request_id,preference_key)
);
CREATE TABLE storefront_guest_feedback_claims (
    ticket VARCHAR(36) NOT NULL PRIMARY KEY,
    guest_journey_id VARCHAR(36) NOT NULL,
    guest_user_id VARCHAR(190) NOT NULL,
    member_user_id VARCHAR(190) NOT NULL,
    member_session_hash VARCHAR(64) NOT NULL,
    claimed BOOLEAN NOT NULL DEFAULT FALSE,
    expires_at TIMESTAMP NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
