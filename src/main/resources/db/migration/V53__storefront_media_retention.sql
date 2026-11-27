ALTER TABLE storefront_journeys
    ADD COLUMN media_purged_at TIMESTAMP(6) NULL AFTER end_reason,
    ADD KEY ix_storefront_journey_media_retention (media_purged_at, ended_at, expires_at);
