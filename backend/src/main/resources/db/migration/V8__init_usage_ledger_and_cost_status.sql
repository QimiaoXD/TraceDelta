-- M5 Post-Audit Fix: Unified persistent usage ledger (TARGET / JUDGE / EMBEDDING) & honest cost accounting status

CREATE TABLE eval_usage_record (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    run_id BIGINT NOT NULL,
    eval_result_id BIGINT NULL,
    case_key VARCHAR(128) NULL,
    attempt_no INT NOT NULL DEFAULT 0,
    category VARCHAR(32) NOT NULL,
    provider_type VARCHAR(32) NULL,
    model_name VARCHAR(128) NULL,
    input_tokens INT NOT NULL DEFAULT 0,
    output_tokens INT NOT NULL DEFAULT 0,
    cost_usd DECIMAL(14, 8) NULL,
    cost_status VARCHAR(32) NOT NULL DEFAULT 'KNOWN_ZERO',
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_eval_usage_run_cat ON eval_usage_record (run_id, category);
CREATE INDEX idx_eval_usage_result ON eval_usage_record (eval_result_id);

ALTER TABLE eval_run ADD COLUMN cost_accounting_status VARCHAR(32) NULL;
ALTER TABLE eval_run ADD COLUMN target_input_tokens BIGINT NOT NULL DEFAULT 0;
ALTER TABLE eval_run ADD COLUMN target_output_tokens BIGINT NOT NULL DEFAULT 0;
ALTER TABLE eval_run ADD COLUMN target_cost_usd DECIMAL(14, 6) NOT NULL DEFAULT 0;
ALTER TABLE eval_run ADD COLUMN judge_input_tokens BIGINT NOT NULL DEFAULT 0;
ALTER TABLE eval_run ADD COLUMN judge_output_tokens BIGINT NOT NULL DEFAULT 0;
ALTER TABLE eval_run ADD COLUMN judge_cost_usd DECIMAL(14, 6) NOT NULL DEFAULT 0;
ALTER TABLE eval_run ADD COLUMN embedding_input_tokens BIGINT NOT NULL DEFAULT 0;
ALTER TABLE eval_run ADD COLUMN embedding_cost_usd DECIMAL(14, 6) NOT NULL DEFAULT 0;

ALTER TABLE eval_result ADD COLUMN cost_status VARCHAR(32) NULL;
