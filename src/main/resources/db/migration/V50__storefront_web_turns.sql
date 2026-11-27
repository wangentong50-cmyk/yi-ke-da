CREATE TABLE storefront_web_request (
    journey_id CHAR(36) NOT NULL,
    request_id CHAR(36) NOT NULL,
    request_kind VARCHAR(24) NOT NULL,
    request_hash CHAR(64) NOT NULL,
    status VARCHAR(16) NOT NULL,
    http_status SMALLINT NULL,
    response_json LONGTEXT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (journey_id, request_id),
    CONSTRAINT fk_storefront_web_request_journey FOREIGN KEY (journey_id)
        REFERENCES storefront_journeys(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE storefront_web_timeline (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    journey_id CHAR(36) NOT NULL,
    request_id CHAR(36) NOT NULL,
    role VARCHAR(16) NOT NULL,
    payload_json LONGTEXT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE KEY uq_storefront_web_timeline_request_role (journey_id, request_id, role),
    KEY ix_storefront_web_timeline_journey (journey_id, id),
    CONSTRAINT fk_storefront_web_timeline_journey FOREIGN KEY (journey_id)
        REFERENCES storefront_journeys(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
