ALTER TABLE storefront_web_request
    ADD COLUMN payload_json LONGTEXT NULL AFTER response_json,
    ADD COLUMN lease_owner CHAR(36) NULL AFTER payload_json,
    ADD COLUMN lease_until TIMESTAMP(6) NULL AFTER lease_owner,
    ADD COLUMN attempt_count INT NOT NULL DEFAULT 0 AFTER lease_until,
    ADD KEY ix_storefront_web_request_dispatch (status, created_at),
    ADD KEY ix_storefront_web_request_lease (status, lease_until);
