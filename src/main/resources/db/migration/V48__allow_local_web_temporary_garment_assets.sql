-- Browser visitors are scoped by their app user and have no managed bot instance ID.
-- Cutout asset ownership remains keyed by app_user_id + reference_id.
ALTER TABLE temporary_garment_cutout_assets
    MODIFY COLUMN instance_id VARCHAR(128) NULL;
