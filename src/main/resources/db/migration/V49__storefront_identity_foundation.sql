-- AI fashion guide storefront identity foundation.
-- Devices identify a managed in-store terminal. Customer sessions are separate, opaque and revocable.

CREATE TABLE storefront_stores (
    id BIGINT NOT NULL AUTO_INCREMENT,
    store_code VARCHAR(64) NOT NULL,
    display_name VARCHAR(255) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMP(6) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_storefront_stores_code (store_code),
    CONSTRAINT chk_storefront_stores_status CHECK (status IN ('ACTIVE', 'DISABLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE storefront_devices (
    id CHAR(36) NOT NULL,
    store_id BIGINT NOT NULL,
    device_code VARCHAR(64) NOT NULL,
    display_name VARCHAR(255) NOT NULL,
    activation_token_hash CHAR(64) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    last_seen_at TIMESTAMP(6) NULL,
    created_at TIMESTAMP(6) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_storefront_device_code (store_id, device_code),
    UNIQUE KEY uk_storefront_device_token (activation_token_hash),
    KEY idx_storefront_device_status (store_id, status),
    CONSTRAINT fk_storefront_device_store FOREIGN KEY (store_id) REFERENCES storefront_stores(id),
    CONSTRAINT chk_storefront_device_status CHECK (status IN ('ACTIVE', 'REVOKED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE storefront_member_accounts (
    id CHAR(36) NOT NULL,
    store_id BIGINT NOT NULL,
    app_user_id BIGINT NOT NULL,
    login_name VARCHAR(128) NOT NULL,
    login_name_normalized VARCHAR(128) NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    display_name VARCHAR(255) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    password_changed_at TIMESTAMP(6) NOT NULL,
    last_login_at TIMESTAMP(6) NULL,
    created_at TIMESTAMP(6) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_storefront_member_login (store_id, login_name_normalized),
    UNIQUE KEY uk_storefront_member_app_user (app_user_id),
    KEY idx_storefront_member_status (store_id, status),
    CONSTRAINT fk_storefront_member_store FOREIGN KEY (store_id) REFERENCES storefront_stores(id),
    CONSTRAINT fk_storefront_member_app_user FOREIGN KEY (app_user_id) REFERENCES app_users(id),
    CONSTRAINT chk_storefront_member_status CHECK (status IN ('ACTIVE', 'LOCKED', 'DISABLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE storefront_member_identities (
    id BIGINT NOT NULL AUTO_INCREMENT,
    member_id CHAR(36) NOT NULL,
    provider VARCHAR(32) NOT NULL,
    provider_subject VARCHAR(255) NOT NULL,
    verified_at TIMESTAMP(6) NULL,
    created_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_storefront_member_identity (provider, provider_subject),
    KEY idx_storefront_identity_member (member_id),
    CONSTRAINT fk_storefront_identity_member FOREIGN KEY (member_id)
        REFERENCES storefront_member_accounts(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE storefront_journeys (
    id CHAR(36) NOT NULL,
    store_id BIGINT NOT NULL,
    device_id CHAR(36) NOT NULL,
    principal_type VARCHAR(16) NOT NULL,
    visitor_id CHAR(36) NULL,
    member_id CHAR(36) NULL,
    conversation_id CHAR(36) NOT NULL,
    scoped_user_id VARCHAR(255) NOT NULL,
    state VARCHAR(48) NOT NULL DEFAULT 'NEW',
    revision BIGINT NOT NULL DEFAULT 0,
    started_at TIMESTAMP(6) NOT NULL,
    last_activity_at TIMESTAMP(6) NOT NULL,
    expires_at TIMESTAMP(6) NOT NULL,
    ended_at TIMESTAMP(6) NULL,
    end_reason VARCHAR(32) NOT NULL DEFAULT '',
    PRIMARY KEY (id),
    UNIQUE KEY uk_storefront_journey_conversation (conversation_id),
    KEY idx_storefront_journey_device_active (device_id, ended_at, expires_at),
    KEY idx_storefront_journey_member_recent (member_id, started_at DESC),
    KEY idx_storefront_journey_visitor (visitor_id),
    CONSTRAINT fk_storefront_journey_store FOREIGN KEY (store_id) REFERENCES storefront_stores(id),
    CONSTRAINT fk_storefront_journey_device FOREIGN KEY (device_id) REFERENCES storefront_devices(id),
    CONSTRAINT fk_storefront_journey_member FOREIGN KEY (member_id)
        REFERENCES storefront_member_accounts(id),
    CONSTRAINT chk_storefront_journey_principal CHECK (principal_type IN ('GUEST', 'MEMBER')),
    CONSTRAINT chk_storefront_journey_owner CHECK (
        (principal_type = 'GUEST' AND visitor_id IS NOT NULL AND member_id IS NULL)
        OR (principal_type = 'MEMBER' AND visitor_id IS NULL AND member_id IS NOT NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE storefront_sessions (
    session_key_hash CHAR(64) NOT NULL,
    store_id BIGINT NOT NULL,
    device_id CHAR(36) NOT NULL,
    principal_type VARCHAR(16) NOT NULL,
    member_id CHAR(36) NULL,
    journey_id CHAR(36) NOT NULL,
    scoped_user_id VARCHAR(255) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    last_seen_at TIMESTAMP(6) NOT NULL,
    expires_at TIMESTAMP(6) NOT NULL,
    revoked_at TIMESTAMP(6) NULL,
    PRIMARY KEY (session_key_hash),
    KEY idx_storefront_session_expiry (expires_at, revoked_at),
    KEY idx_storefront_session_member (member_id, revoked_at),
    KEY idx_storefront_session_device (device_id, revoked_at),
    CONSTRAINT fk_storefront_session_store FOREIGN KEY (store_id) REFERENCES storefront_stores(id),
    CONSTRAINT fk_storefront_session_device FOREIGN KEY (device_id) REFERENCES storefront_devices(id),
    CONSTRAINT fk_storefront_session_member FOREIGN KEY (member_id)
        REFERENCES storefront_member_accounts(id) ON DELETE CASCADE,
    CONSTRAINT fk_storefront_session_journey FOREIGN KEY (journey_id)
        REFERENCES storefront_journeys(id) ON DELETE CASCADE,
    CONSTRAINT chk_storefront_session_principal CHECK (principal_type IN ('GUEST', 'MEMBER'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE storefront_member_consents (
    id BIGINT NOT NULL AUTO_INCREMENT,
    member_id CHAR(36) NOT NULL,
    consent_type VARCHAR(48) NOT NULL,
    consent_version VARCHAR(32) NOT NULL,
    granted BOOLEAN NOT NULL,
    granted_at TIMESTAMP(6) NULL,
    revoked_at TIMESTAMP(6) NULL,
    source VARCHAR(32) NOT NULL DEFAULT 'STOREFRONT',
    created_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (id),
    KEY idx_storefront_consent_member_type (member_id, consent_type, created_at DESC),
    CONSTRAINT fk_storefront_consent_member FOREIGN KEY (member_id)
        REFERENCES storefront_member_accounts(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
