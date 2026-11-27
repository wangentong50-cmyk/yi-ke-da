ALTER TABLE fashion_sent_artifact_bindings
    DROP CHECK chk_fashion_sent_binding_rank,
    ADD CONSTRAINT chk_fashion_sent_binding_rank
        CHECK (display_rank BETWEEN 1 AND 255);
