-- Durable identity and state for the production iLink inbox and reply parts.
CREATE TABLE ilink_inbox (
    id BIGINT NOT NULL AUTO_INCREMENT,
    instance_id VARCHAR(128) NOT NULL,
    message_id VARCHAR(128) NOT NULL,
    scoped_user_id VARCHAR(255) NOT NULL,
    payload_json JSON NOT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'RECEIVED',
    attempts INT NOT NULL DEFAULT 0,
    lease_owner VARCHAR(128) NULL,
    lease_until TIMESTAMP NULL,
    next_attempt_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    received_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    completed_at TIMESTAMP NULL,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_ilink_inbox_instance_message (instance_id, message_id),
    KEY idx_ilink_inbox_due (status, next_attempt_at, lease_until),
    KEY idx_ilink_inbox_user_order (scoped_user_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE agent_operations (
    operation_id VARCHAR(128) NOT NULL,
    inbox_id BIGINT NOT NULL,
    operation_type VARCHAR(48) NOT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'RECEIVED',
    asset_id VARCHAR(64) NULL,
    asset_version INT NULL,
    provider_request_id VARCHAR(255) NULL,
    lease_owner VARCHAR(128) NULL,
    lease_until TIMESTAMP NULL,
    failure_code VARCHAR(96) NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (operation_id),
    KEY idx_agent_operations_inbox (inbox_id),
    KEY idx_agent_operations_lease (status, lease_until),
    CONSTRAINT fk_agent_operations_inbox FOREIGN KEY (inbox_id) REFERENCES ilink_inbox(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE ilink_outbox_parts (
    part_id VARCHAR(160) NOT NULL,
    inbox_id BIGINT NOT NULL,
    ordinal_number INT NOT NULL,
    part_type VARCHAR(32) NOT NULL,
    text_content TEXT NULL,
    asset_id VARCHAR(64) NULL,
    asset_version INT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    attempts INT NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    lease_owner VARCHAR(128) NULL,
    lease_until TIMESTAMP NULL,
    context_token_observed_at TIMESTAMP NULL,
    platform_accepted_at TIMESTAMP NULL,
    failure_code VARCHAR(96) NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (part_id),
    UNIQUE KEY uk_ilink_outbox_inbox_ordinal (inbox_id, ordinal_number),
    KEY idx_ilink_outbox_due (status, next_attempt_at, lease_until),
    CONSTRAINT fk_ilink_outbox_inbox FOREIGN KEY (inbox_id) REFERENCES ilink_inbox(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE ilink_send_attempts (
    id BIGINT NOT NULL AUTO_INCREMENT,
    part_id VARCHAR(160) NOT NULL,
    attempt_number INT NOT NULL,
    status VARCHAR(32) NOT NULL,
    provider_request_id VARCHAR(255) NULL,
    failure_code VARCHAR(96) NULL,
    started_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    finished_at TIMESTAMP NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_ilink_send_attempt (part_id, attempt_number),
    CONSTRAINT fk_ilink_send_part FOREIGN KEY (part_id) REFERENCES ilink_outbox_parts(part_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE image_asset_work_leases (
    operation_id VARCHAR(128) NOT NULL,
    external_user_id VARCHAR(255) NOT NULL,
    asset_id VARCHAR(64) NOT NULL,
    asset_version INT NOT NULL,
    operation_type VARCHAR(48) NOT NULL,
    lease_until TIMESTAMP NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (operation_id, external_user_id, asset_id, asset_version),
    KEY idx_image_asset_work_leases_asset (external_user_id, asset_id, asset_version, lease_until)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
