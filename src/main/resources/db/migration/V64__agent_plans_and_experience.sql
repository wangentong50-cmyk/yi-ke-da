CREATE TABLE agent_plans (
  plan_id CHAR(36) NOT NULL PRIMARY KEY,
  journey_id CHAR(36) NOT NULL,
  scoped_user_id VARCHAR(255) NOT NULL,
  goal_action VARCHAR(80) NOT NULL,
  mode VARCHAR(24) NOT NULL,
  status VARCHAR(24) NOT NULL,
  revision INT NOT NULL DEFAULT 1,
  fact_version VARCHAR(64) NOT NULL,
  policy_version VARCHAR(64) NOT NULL,
  goal_json JSON NOT NULL,
  model_requests_used INT NOT NULL DEFAULT 0,
  tool_rounds_used INT NOT NULL DEFAULT 0,
  iteration_count INT NOT NULL DEFAULT 0,
  created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  expires_at TIMESTAMP(6) NOT NULL,
  INDEX idx_plan_owned (journey_id,scoped_user_id,created_at),
  INDEX idx_plan_status (status,expires_at),
  CONSTRAINT fk_plan_journey FOREIGN KEY (journey_id) REFERENCES storefront_journeys(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE agent_plan_steps (
  plan_id CHAR(36) NOT NULL,
  revision INT NOT NULL,
  step_id VARCHAR(64) NOT NULL,
  action VARCHAR(100) NOT NULL,
  status VARCHAR(24) NOT NULL,
  depends_on_json JSON NOT NULL,
  input_fingerprint VARCHAR(64) NOT NULL,
  result_refs_json JSON NOT NULL,
  attempt_count INT NOT NULL DEFAULT 0,
  PRIMARY KEY (plan_id,revision,step_id),
  CONSTRAINT fk_plan_step FOREIGN KEY (plan_id) REFERENCES agent_plans(plan_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE agent_plan_revisions (
  plan_id CHAR(36) NOT NULL,
  revision INT NOT NULL,
  base_revision INT NOT NULL,
  request_id VARCHAR(64) NOT NULL,
  reason VARCHAR(80) NOT NULL,
  changes_json JSON NOT NULL,
  created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (plan_id,revision),
  CONSTRAINT fk_plan_revision FOREIGN KEY (plan_id) REFERENCES agent_plans(plan_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE agent_plan_operations (
  journey_id CHAR(36) NOT NULL,
  request_id VARCHAR(64) NOT NULL,
  scoped_user_id VARCHAR(255) NOT NULL,
  plan_id CHAR(36) NOT NULL,
  revision INT NOT NULL,
  state VARCHAR(24) NOT NULL DEFAULT 'RUNNING',
  budget_recorded BOOLEAN NOT NULL DEFAULT FALSE,
  model_reservations INT NOT NULL DEFAULT 0,
  tool_reservations INT NOT NULL DEFAULT 0,
  PRIMARY KEY (journey_id,request_id),
  CONSTRAINT fk_plan_operation FOREIGN KEY (plan_id) REFERENCES agent_plans(plan_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE agent_plan_receipts (
  task_id VARCHAR(64) NOT NULL PRIMARY KEY,
  scoped_user_id VARCHAR(255) NOT NULL,
  plan_id CHAR(36) NOT NULL,
  revision INT NOT NULL,
  request_id VARCHAR(64) NOT NULL,
  status VARCHAR(24) NOT NULL,
  asset_id VARCHAR(64) NOT NULL DEFAULT '',
  asset_version INT NOT NULL DEFAULT 0,
  updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  INDEX idx_plan_receipt (plan_id,revision,status),
  CONSTRAINT fk_plan_receipt FOREIGN KEY (plan_id) REFERENCES agent_plans(plan_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE agent_experience_cases (
  case_id CHAR(36) NOT NULL PRIMARY KEY,
  source_plan_id CHAR(36) NOT NULL,
  source_revision INT NOT NULL,
  capability VARCHAR(80) NOT NULL,
  error_code VARCHAR(64) NOT NULL,
  facts_json JSON NOT NULL,
  created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  UNIQUE KEY uq_experience_source (source_plan_id,source_revision,error_code),
  INDEX idx_experience_error (capability,error_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE agent_experience_policies (
  policy_id CHAR(36) NOT NULL PRIMARY KEY,
  version INT NOT NULL,
  capability VARCHAR(80) NOT NULL,
  error_code VARCHAR(64) NOT NULL,
  state VARCHAR(24) NOT NULL,
  actions_json JSON NOT NULL,
  evidence_case_ids_json JSON NOT NULL,
  evaluation_json JSON NOT NULL,
  replay_json JSON NOT NULL,
  updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  INDEX idx_experience_active (capability,error_code,state)
  ,UNIQUE KEY uq_experience_version (capability,error_code,version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
