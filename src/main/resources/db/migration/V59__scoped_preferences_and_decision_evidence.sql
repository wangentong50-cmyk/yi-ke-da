ALTER TABLE fashion_user_preferences
    ADD COLUMN scope_type VARCHAR(32) NOT NULL DEFAULT 'EXPLICIT_GLOBAL',
    ADD COLUMN scope_code VARCHAR(64) NOT NULL DEFAULT '',
    DROP INDEX uk_fashion_user_preference_current,
    ADD UNIQUE KEY uk_fashion_user_preference_scope
      (app_user_id,scope_type,scope_code,dimension_code,value_code,polarity);

-- Old item-derived preferences have no reliable historical category snapshot.
-- Preserve them for review rather than silently applying them to every category.
UPDATE fashion_user_preferences SET scope_type='UNSCOPED_LEGACY'
 WHERE source IN ('MEMBER_CONFIRMED','CURRENT_JOURNEY','USER_SEARCH_FEEDBACK','USER_DECLARED');

ALTER TABLE storefront_candidate_feedback ADD COLUMN outfit_context_key VARCHAR(191) NOT NULL DEFAULT '';

CREATE TABLE fashion_preference_evidence (
    journey_id CHAR(36) NOT NULL,
    feedback_id VARCHAR(64) NOT NULL,
    preference_id BIGINT NOT NULL,
    update_json LONGTEXT NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (journey_id,feedback_id,preference_id),
    KEY ix_preference_evidence_current (preference_id,active,created_at),
    CONSTRAINT fk_preference_evidence_preference FOREIGN KEY (preference_id)
      REFERENCES fashion_user_preferences(id) ON DELETE CASCADE
);

CREATE TABLE fashion_recommendation_decisions (
    decision_id CHAR(36) NOT NULL PRIMARY KEY,
    journey_id VARCHAR(64) NOT NULL DEFAULT '',
    request_id VARCHAR(64) NOT NULL DEFAULT '',
    scoped_user_id VARCHAR(255) NOT NULL,
    trace_id VARCHAR(64) NOT NULL,
    decision_kind VARCHAR(32) NOT NULL,
    elapsed_ms BIGINT NOT NULL DEFAULT 0,
    result_count INT NOT NULL DEFAULT 0,
    snapshot_json LONGTEXT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    KEY ix_recommendation_decision_owner (scoped_user_id,journey_id,created_at),
    KEY ix_recommendation_decision_trace (trace_id,created_at)
);
