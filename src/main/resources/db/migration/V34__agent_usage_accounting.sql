-- Provider-reported usage is optional; unknown usage remains explicitly unreported.
ALTER TABLE agent_runs
    ADD COLUMN reported_prompt_tokens BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN reported_completion_tokens BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN reported_total_tokens BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN reported_usage_calls INT NOT NULL DEFAULT 0;

ALTER TABLE agent_steps
    ADD COLUMN reported_prompt_tokens BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN reported_completion_tokens BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN reported_total_tokens BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN usage_reported BOOLEAN NOT NULL DEFAULT FALSE;
