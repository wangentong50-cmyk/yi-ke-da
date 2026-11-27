ALTER TABLE storefront_photo_drafts
    ADD COLUMN photo_purpose VARCHAR(32) NOT NULL DEFAULT 'AUTO';
