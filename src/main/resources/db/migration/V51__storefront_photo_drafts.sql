CREATE TABLE storefront_photo_drafts (
    journey_id CHAR(36) NOT NULL,
    draft_id CHAR(36) NOT NULL,
    request_hash CHAR(64) NOT NULL,
    state VARCHAR(16) NOT NULL,
    image_refs_json LONGTEXT NOT NULL,
    prompt_text TEXT NOT NULL,
    due_at TIMESTAMP(6) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (journey_id, draft_id),
    KEY ix_storefront_photo_drafts_due (state, due_at),
    CONSTRAINT fk_storefront_photo_drafts_journey FOREIGN KEY (journey_id)
        REFERENCES storefront_journeys(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
