-- Canonical colors for the general Agent path; guide TARGET queries remain in visual_guide_state.
CREATE TABLE fashion_color_policy_state (
 scoped_user_id VARCHAR(191) NOT NULL, journey_id VARCHAR(191) NOT NULL,
 revision BIGINT NOT NULL DEFAULT 0, policy_json JSON NOT NULL,
 updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
 PRIMARY KEY (scoped_user_id, journey_id)
);
CREATE TABLE fashion_color_policy_events (
 scoped_user_id VARCHAR(191) NOT NULL, journey_id VARCHAR(191) NOT NULL, request_id VARCHAR(191) NOT NULL,
 revision BIGINT NOT NULL, policy_json JSON NOT NULL,
 created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
 PRIMARY KEY (scoped_user_id, journey_id, request_id)
);
