CREATE TABLE fashion_color_palette_versions (
 revision BIGINT NOT NULL PRIMARY KEY, payload_json JSON NOT NULL,
 published_by VARCHAR(191) NOT NULL, created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE fashion_color_palette_state (
 id INT NOT NULL PRIMARY KEY, revision BIGINT NOT NULL
);
CREATE TABLE fashion_color_term_proposals (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, term VARCHAR(191) NOT NULL,
 palette_version VARCHAR(191) NOT NULL, candidates_json JSON NULL, status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
 created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uq_color_term_version(term,palette_version)
);
CREATE TABLE fashion_color_clarifications (
 scoped_user_id VARCHAR(191) NOT NULL, journey_id VARCHAR(191) NOT NULL,
 request_id VARCHAR(191) NOT NULL, original_prompt TEXT NOT NULL,
 question TEXT NOT NULL, updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
 PRIMARY KEY(scoped_user_id,journey_id)
);
