CREATE TABLE fashion_photo_recognitions (
    id CHAR(36) NOT NULL PRIMARY KEY,
    journey_id VARCHAR(64) NOT NULL,
    scoped_user_id VARCHAR(200) NOT NULL,
    image_key CHAR(64) NOT NULL,
    revision INT NOT NULL DEFAULT 1,
    status VARCHAR(32) NOT NULL,
    original_json JSON NOT NULL,
    result_json JSON NOT NULL,
    resume_prompt TEXT NOT NULL,
    expires_at TIMESTAMP(6) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_photo_recognition_image(journey_id,image_key),
    KEY ix_photo_recognition_owner(journey_id,scoped_user_id,expires_at)
);
CREATE TABLE fashion_photo_recognition_decisions (
    recognition_id CHAR(36) NOT NULL,
    request_id CHAR(36) NOT NULL,
    request_hash CHAR(64) NOT NULL,
    previous_revision INT NOT NULL,
    result_json JSON NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY(recognition_id,request_id),
    CONSTRAINT fk_photo_recognition_decision FOREIGN KEY(recognition_id) REFERENCES fashion_photo_recognitions(id) ON DELETE CASCADE
);
