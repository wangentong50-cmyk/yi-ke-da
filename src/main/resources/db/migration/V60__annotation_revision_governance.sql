CREATE TABLE fashion_annotation_revisions (
    revision_id CHAR(36) NOT NULL PRIMARY KEY,
    reference_code VARCHAR(160) NOT NULL,
    content_hash CHAR(64) NOT NULL,
    taxonomy_version VARCHAR(64) NOT NULL,
    schema_version VARCHAR(32) NOT NULL,
    source_code VARCHAR(32) NOT NULL,
    review_status VARCHAR(32) NOT NULL,
    issues_json LONGTEXT NOT NULL,
    annotation_json LONGTEXT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_annotation_revision (reference_code,content_hash,taxonomy_version),
    KEY ix_annotation_review (review_status,created_at)
);

INSERT INTO fashion_annotation_revisions
(revision_id,reference_code,content_hash,taxonomy_version,schema_version,source_code,review_status,issues_json,annotation_json)
SELECT UUID(),reference_code,SHA2(annotation_json,256),'legacy-unreviewed',annotation_schema_version,
       'LEGACY_IMPORT','REVIEW_REQUIRED','["LEGACY_FIELD_PROVENANCE_UNVERIFIED"]',annotation_json
FROM fashion_reference_looks;

ALTER TABLE fashion_reference_semantic_index_jobs ADD COLUMN generation BIGINT NOT NULL DEFAULT 0;
UPDATE fashion_reference_semantic_index_jobs SET status='PENDING',attempts=0,generation=generation+1,
    lease_until=NULL,next_attempt_at=CURRENT_TIMESTAMP WHERE operation='UPSERT';

CREATE TABLE fashion_task_decision_bindings (
    task_id VARCHAR(191) NOT NULL PRIMARY KEY,
    scoped_user_id VARCHAR(255) NOT NULL,
    journey_id VARCHAR(64) NOT NULL,
    request_id VARCHAR(64) NOT NULL,
    started_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    terminal_at TIMESTAMP(6) NULL,
    KEY ix_fashion_task_decision_owner (scoped_user_id,journey_id,request_id)
);
