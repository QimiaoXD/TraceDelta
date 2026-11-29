ALTER TABLE eval_run ADD COLUMN rule_eval_enabled BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE eval_run ADD COLUMN evaluator_config_snapshot_json TEXT;
ALTER TABLE eval_run ADD COLUMN scored_cases INT NOT NULL DEFAULT 0;
ALTER TABLE eval_run ADD COLUMN passed_cases INT NOT NULL DEFAULT 0;
ALTER TABLE eval_run ADD COLUMN score_failed_cases INT NOT NULL DEFAULT 0;
ALTER TABLE eval_run ADD COLUMN unscored_cases INT NOT NULL DEFAULT 0;
ALTER TABLE eval_run ADD COLUMN pass_rate DECIMAL(6, 4) NULL;
ALTER TABLE eval_run ADD COLUMN avg_quality_score DECIMAL(6, 4) NULL;

ALTER TABLE eval_result ADD COLUMN quality_score DECIMAL(6, 4) NULL;
ALTER TABLE eval_result ADD COLUMN assertion_total INT NOT NULL DEFAULT 0;
ALTER TABLE eval_result ADD COLUMN assertion_passed INT NOT NULL DEFAULT 0;

CREATE INDEX idx_eval_result_run_conclusion ON eval_result (run_id, score_conclusion);

CREATE TABLE eval_score (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    run_id BIGINT NOT NULL,
    eval_result_id BIGINT NOT NULL,
    case_key VARCHAR(128) NOT NULL,
    evaluator_type VARCHAR(64) NOT NULL,
    evaluator_name VARCHAR(128) NOT NULL,
    assertion_index INT NOT NULL DEFAULT 0,
    score DECIMAL(6, 4) NOT NULL,
    passed BOOLEAN NOT NULL,
    reason VARCHAR(1000),
    detail_json LONGTEXT,
    created_at DATETIME NOT NULL,
    CONSTRAINT uk_eval_score_result_item UNIQUE (eval_result_id, evaluator_type, assertion_index)
);

CREATE INDEX idx_eval_score_run ON eval_score (run_id);
CREATE INDEX idx_eval_score_result ON eval_score (eval_result_id);
CREATE INDEX idx_eval_score_run_type ON eval_score (run_id, evaluator_type, passed);

CREATE TABLE eval_diff_report (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(160) NOT NULL,
    base_run_id BIGINT NOT NULL,
    candidate_run_id BIGINT NOT NULL,
    base_run_name_snapshot VARCHAR(160) NOT NULL,
    candidate_run_name_snapshot VARCHAR(160) NOT NULL,
    thresholds_json TEXT NOT NULL,
    aligned_cases INT NOT NULL DEFAULT 0,
    fair_aligned_cases INT NOT NULL DEFAULT 0,
    unfair_cases INT NOT NULL DEFAULT 0,
    base_only_cases INT NOT NULL DEFAULT 0,
    candidate_only_cases INT NOT NULL DEFAULT 0,
    functional_regressions INT NOT NULL DEFAULT 0,
    functional_improvements INT NOT NULL DEFAULT 0,
    quality_regressions INT NOT NULL DEFAULT 0,
    quality_improvements INT NOT NULL DEFAULT 0,
    performance_regressions INT NOT NULL DEFAULT 0,
    cost_regressions INT NOT NULL DEFAULT 0,
    reliability_regressions INT NOT NULL DEFAULT 0,
    reliability_improvements INT NOT NULL DEFAULT 0,
    base_pass_rate DECIMAL(6, 4),
    candidate_pass_rate DECIMAL(6, 4),
    pass_rate_delta DECIMAL(7, 4),
    base_avg_quality_score DECIMAL(6, 4),
    candidate_avg_quality_score DECIMAL(6, 4),
    avg_quality_score_delta DECIMAL(7, 4),
    base_avg_latency_ms BIGINT,
    candidate_avg_latency_ms BIGINT,
    base_p95_latency_ms BIGINT,
    candidate_p95_latency_ms BIGINT,
    base_total_tokens BIGINT NOT NULL DEFAULT 0,
    candidate_total_tokens BIGINT NOT NULL DEFAULT 0,
    base_total_cost_usd DECIMAL(14, 6) NOT NULL DEFAULT 0,
    candidate_total_cost_usd DECIMAL(14, 6) NOT NULL DEFAULT 0,
    base_exec_failure_rate DECIMAL(6, 4),
    candidate_exec_failure_rate DECIMAL(6, 4),
    summary_json LONGTEXT,
    created_at DATETIME NOT NULL
);

CREATE INDEX idx_eval_diff_created ON eval_diff_report (created_at);
CREATE INDEX idx_eval_diff_runs ON eval_diff_report (base_run_id, candidate_run_id);

CREATE TABLE eval_diff_case (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    diff_id BIGINT NOT NULL,
    case_key VARCHAR(128) NOT NULL,
    alignment_status VARCHAR(32) NOT NULL,
    fair_comparison BOOLEAN NOT NULL DEFAULT TRUE,
    base_result_id BIGINT,
    candidate_result_id BIGINT,
    base_trace_id CHAR(32),
    candidate_trace_id CHAR(32),
    base_case_hash CHAR(64),
    candidate_case_hash CHAR(64),
    base_status VARCHAR(32),
    candidate_status VARCHAR(32),
    base_score_conclusion VARCHAR(32),
    candidate_score_conclusion VARCHAR(32),
    base_quality_score DECIMAL(6, 4),
    candidate_quality_score DECIMAL(6, 4),
    quality_delta DECIMAL(7, 4),
    base_latency_ms BIGINT,
    candidate_latency_ms BIGINT,
    latency_ratio DECIMAL(10, 4),
    base_tokens INT,
    candidate_tokens INT,
    token_ratio DECIMAL(10, 4),
    base_cost_usd DECIMAL(14, 6),
    candidate_cost_usd DECIMAL(14, 6),
    cost_ratio DECIMAL(10, 4),
    functional_regressed BOOLEAN NOT NULL DEFAULT FALSE,
    functional_improved BOOLEAN NOT NULL DEFAULT FALSE,
    quality_regressed BOOLEAN NOT NULL DEFAULT FALSE,
    quality_improved BOOLEAN NOT NULL DEFAULT FALSE,
    performance_regressed BOOLEAN NOT NULL DEFAULT FALSE,
    cost_regressed BOOLEAN NOT NULL DEFAULT FALSE,
    reliability_regressed BOOLEAN NOT NULL DEFAULT FALSE,
    reliability_improved BOOLEAN NOT NULL DEFAULT FALSE,
    any_regressed BOOLEAN NOT NULL DEFAULT FALSE,
    regressed_dimensions_json VARCHAR(255),
    diagnostics_json LONGTEXT,
    CONSTRAINT uk_eval_diff_case UNIQUE (diff_id, case_key)
);

CREATE INDEX idx_eval_diff_case_diff ON eval_diff_case (diff_id, any_regressed);
