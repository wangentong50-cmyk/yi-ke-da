-- Bind the latest operation hint to one inbound confirmation request and make
-- recent lookup follow the latest retry/update time across process restarts.
ALTER TABLE fashion_wardrobe_confirmation_attempts
    ADD COLUMN request_id CHAR(36) NULL AFTER instance_id,
    ADD KEY idx_fashion_confirmation_attempt_user_updated (app_user_id, updated_at DESC);
