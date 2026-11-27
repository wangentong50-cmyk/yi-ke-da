ALTER TABLE fashion_recommendation_pending_actions
    DROP CHECK chk_fashion_pending_status;

ALTER TABLE fashion_recommendation_pending_actions
    ADD CONSTRAINT chk_fashion_pending_status
        CHECK (action_status IN ('AWAITING_OPTION_SELECTION', 'AWAITING_EXTERNAL_PERMISSION',
            'AWAITING_TRY_ON_CONFIRMATION', 'TRY_ON_CONFIRMED', 'TRY_ON_RUNNING',
            'COMPLETED', 'CANCELLED', 'EXPIRED'));
