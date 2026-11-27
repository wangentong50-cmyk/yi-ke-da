CREATE TABLE ai_cost_budgets (
  scoped_user_id VARCHAR(255) NOT NULL,
  scope_id VARCHAR(128) NOT NULL,
  currency VARCHAR(12) NOT NULL,
  limit_amount DECIMAL(18,6) NOT NULL,
  reserved_amount DECIMAL(18,6) NOT NULL DEFAULT 0,
  charged_amount DECIMAL(18,6) NOT NULL DEFAULT 0,
  updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  PRIMARY KEY (scoped_user_id,scope_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE ai_cost_calls (
  call_id CHAR(36) NOT NULL PRIMARY KEY,
  scoped_user_id VARCHAR(255) NOT NULL,
  scope_id VARCHAR(128) NOT NULL,
  request_id VARCHAR(128) NOT NULL,
  call_kind VARCHAR(32) NOT NULL,
  model VARCHAR(160) NOT NULL,
  currency VARCHAR(12) NOT NULL,
  reserved_ceiling DECIMAL(18,6) NOT NULL,
  actual_cost DECIMAL(18,6) NULL,
  state VARCHAR(32) NOT NULL,
  provider_request_id VARCHAR(160) NOT NULL DEFAULT '',
  reconciliation_operator VARCHAR(128) NOT NULL DEFAULT '',
  reconciliation_reason VARCHAR(500) NOT NULL DEFAULT '',
  reconciliation_receipt VARCHAR(240) NOT NULL DEFAULT '',
  pricing_source VARCHAR(240) NOT NULL,
  input_tokens BIGINT NULL,
  output_tokens BIGINT NULL,
  duration_ms BIGINT NULL,
  created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  INDEX idx_cost_scope (scoped_user_id,scope_id,created_at),
  INDEX idx_cost_unknown (state,updated_at),
  CONSTRAINT fk_cost_budget FOREIGN KEY (scoped_user_id,scope_id) REFERENCES ai_cost_budgets(scoped_user_id,scope_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
