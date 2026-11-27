CREATE TABLE storefront_pending_workflows (
    journey_id CHAR(36) NOT NULL PRIMARY KEY,
    action_code VARCHAR(48) NOT NULL,
    source_request_id CHAR(36) NOT NULL,
    outfit_fingerprint CHAR(64) NOT NULL,
    expires_at TIMESTAMP(6) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    CONSTRAINT fk_storefront_pending_workflows_journey FOREIGN KEY (journey_id)
        REFERENCES storefront_journeys(id),
    KEY ix_storefront_pending_workflows_expiry (expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

ALTER TABLE storefront_photo_drafts
    ADD COLUMN workflow_action VARCHAR(48) NULL AFTER prompt_text,
    ADD COLUMN workflow_source_request_id CHAR(36) NULL AFTER workflow_action,
    ADD COLUMN workflow_outfit_fingerprint CHAR(64) NULL AFTER workflow_source_request_id;
