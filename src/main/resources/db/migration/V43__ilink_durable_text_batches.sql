ALTER TABLE ilink_inbox
    ADD COLUMN batch_parent_id BIGINT NULL AFTER id,
    ADD KEY idx_ilink_inbox_batch_parent (batch_parent_id, status),
    ADD CONSTRAINT fk_ilink_inbox_batch_parent
        FOREIGN KEY (batch_parent_id) REFERENCES ilink_inbox(id);
