ALTER TABLE ai_cost_budgets ADD COLUMN blocked BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE ai_cost_calls ADD COLUMN operation_key CHAR(64) NOT NULL DEFAULT '',
  ADD INDEX idx_cost_operation (scoped_user_id,scope_id,request_id,operation_key,state);

CREATE TABLE ai_cost_call_budget_links (
  call_id CHAR(36) NOT NULL,
  budget_owner VARCHAR(255) NOT NULL,
  budget_scope VARCHAR(128) NOT NULL,
  PRIMARY KEY (call_id,budget_owner,budget_scope),
  CONSTRAINT fk_cost_link_call FOREIGN KEY (call_id) REFERENCES ai_cost_calls(call_id),
  CONSTRAINT fk_cost_link_budget FOREIGN KEY (budget_owner,budget_scope)
    REFERENCES ai_cost_budgets(scoped_user_id,scope_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE fashion_provider_task_scopes (
  task_kind VARCHAR(32) NOT NULL,
  task_id VARCHAR(64) NOT NULL,
  scoped_user_id VARCHAR(255) NOT NULL,
  journey_id VARCHAR(128) NOT NULL,
  request_id VARCHAR(128) NOT NULL,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (task_kind,task_id),
  INDEX idx_provider_task_owner (scoped_user_id,journey_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
