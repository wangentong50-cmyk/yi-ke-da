CREATE TABLE storefront_journey_consents (
    journey_id CHAR(36) NOT NULL,
    consent_type VARCHAR(48) NOT NULL,
    consent_version VARCHAR(64) NOT NULL,
    granted BOOLEAN NOT NULL,
    granted_at TIMESTAMP(6) NULL,
    revoked_at TIMESTAMP(6) NULL,
    notice_snapshot TEXT NOT NULL,
    source VARCHAR(32) NOT NULL DEFAULT 'STOREFRONT',
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (journey_id, consent_type, consent_version),
    KEY ix_storefront_journey_consent_type (journey_id, consent_type, granted, revoked_at),
    CONSTRAINT fk_storefront_journey_consent_journey FOREIGN KEY (journey_id)
        REFERENCES storefront_journeys(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
