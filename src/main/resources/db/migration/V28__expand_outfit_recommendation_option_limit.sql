-- User-facing recommendation pages support up to ten ranked outfits.
ALTER TABLE fashion_outfit_recommendation_runs
    DROP CHECK chk_fashion_outfit_run_limit,
    ADD CONSTRAINT chk_fashion_outfit_run_limit CHECK (requested_limit BETWEEN 1 AND 10);

ALTER TABLE fashion_outfit_recommendation_options
    DROP CHECK chk_fashion_outfit_option_rank,
    ADD CONSTRAINT chk_fashion_outfit_option_rank CHECK (option_rank BETWEEN 1 AND 10);
