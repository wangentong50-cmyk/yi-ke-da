-- Wardrobe ingestion candidates are temporary workflow state, not wardrobe facts.
-- Cap legacy 24-hour drafts at 30 minutes and remove already-expired workflows.
UPDATE fashion_garment_cutout_tasks
SET expires_at = LEAST(expires_at, DATE_ADD(created_at, INTERVAL 30 MINUTE));

UPDATE fashion_clothing_candidates
SET expires_at = LEAST(expires_at, DATE_ADD(created_at, INTERVAL 30 MINUTE));

DELETE FROM fashion_clothing_candidates
WHERE expires_at <= CURRENT_TIMESTAMP;
