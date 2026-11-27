ALTER TABLE ilink_outbox_parts
    ADD COLUMN binary_deleted_at TIMESTAMP NULL AFTER context_token_observed_at,
    ADD KEY idx_ilink_outbox_retention (status, created_at, binary_deleted_at);
