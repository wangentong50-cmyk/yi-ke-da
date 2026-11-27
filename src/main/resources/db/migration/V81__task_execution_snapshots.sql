-- Immutable confirmed revisions, isolated by request; old messages never consult a newer search sheet.
CREATE TABLE storefront_task_snapshots (
 scoped_user_id VARCHAR(191) NOT NULL,
 journey_id VARCHAR(191) NOT NULL,
 request_id VARCHAR(191) NOT NULL,
 revision INT NOT NULL,
 fingerprint VARCHAR(64) NOT NULL,
 snapshot_json JSON NOT NULL,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 PRIMARY KEY(scoped_user_id,journey_id,request_id,revision)
);
CREATE TABLE storefront_task_checkpoints (
 scoped_user_id VARCHAR(191) NOT NULL,
 journey_id VARCHAR(191) NOT NULL,
 request_id VARCHAR(191) NOT NULL,
 revision INT NOT NULL,
 stage VARCHAR(32) NOT NULL,
 details_json JSON NOT NULL,
 updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
 PRIMARY KEY(scoped_user_id,journey_id,request_id,revision,stage)
);
