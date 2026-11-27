-- Recover short-lived image facts and candidate order after an application restart.
CREATE TABLE temporary_garment_selection_sessions (
    id CHAR(36) NOT NULL,
    app_user_id BIGINT NOT NULL,
    instance_id CHAR(36) NULL,
    session_id CHAR(36) NULL,
    state VARCHAR(32) NOT NULL DEFAULT 'REFERENCE_ONLY',
    anchor_reference_id VARCHAR(96) NULL,
    anchor_asset_id VARCHAR(128) NULL,
    anchor_asset_version INT NOT NULL DEFAULT 0,
    candidate_order_json JSON NOT NULL,
    selected_candidate_json JSON NULL,
    snapshot_json JSON NOT NULL,
    expires_at TIMESTAMP(6) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uk_temporary_garment_session_user (app_user_id),
    UNIQUE KEY uk_temporary_garment_session_id (session_id),
    KEY idx_temporary_garment_session_expiry (expires_at),
    CONSTRAINT fk_temporary_garment_session_user
        FOREIGN KEY (app_user_id) REFERENCES app_users(id) ON DELETE CASCADE,
    CONSTRAINT fk_temporary_garment_session_instance
        FOREIGN KEY (instance_id) REFERENCES bot_instances(id) ON DELETE SET NULL,
    CONSTRAINT chk_temporary_garment_session_state
        CHECK (state IN ('REFERENCE_ONLY', 'WAITING_FOR_SELECTION', 'SELECTED')),
    CONSTRAINT chk_temporary_garment_asset_version
        CHECK (anchor_asset_version >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
