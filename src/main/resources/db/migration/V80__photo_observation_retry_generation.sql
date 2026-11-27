-- A human retry is a new bounded execution; lease redelivery keeps the same generation.
ALTER TABLE storefront_photo_observations
  ADD COLUMN retry_generation INT NOT NULL DEFAULT 0,
  ADD COLUMN retry_request_id VARCHAR(100) NOT NULL DEFAULT '';
