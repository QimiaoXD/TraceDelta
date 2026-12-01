ALTER TABLE eval_run ADD COLUMN source_run_id BIGINT NULL;
ALTER TABLE eval_run ADD COLUMN rag_corpus_id BIGINT NULL;
ALTER TABLE eval_run ADD COLUMN llm_judge_enabled BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE eval_run ADD COLUMN gate_rule_id BIGINT NULL;

CREATE INDEX idx_eval_run_source_run ON eval_run (source_run_id);

CREATE TABLE gate_rule (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(128) NOT NULL,
    description VARCHAR(500),
    scope VARCHAR(16) NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    conditions_json LONGTEXT NOT NULL,
    created_at DATETIME NOT NULL,
    updated_at DATETIME NOT NULL,
    CONSTRAINT uk_gate_rule_name UNIQUE (name)
);

CREATE INDEX idx_gate_rule_scope ON gate_rule (scope, enabled);

CREATE TABLE gate_result (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    gate_rule_id BIGINT NOT NULL,
    gate_rule_name_snapshot VARCHAR(128) NOT NULL,
    scope VARCHAR(16) NOT NULL,
    target_id BIGINT NOT NULL,
    target_name_snapshot VARCHAR(160) NOT NULL,
    status VARCHAR(16) NOT NULL,
    total_checks INT NOT NULL,
    passed_checks INT NOT NULL,
    failed_checks INT NOT NULL,
    rule_snapshot_json LONGTEXT NOT NULL,
    triggers_json LONGTEXT NOT NULL,
    evaluated_at DATETIME NOT NULL
);

CREATE INDEX idx_gate_result_scope_target ON gate_result (scope, target_id, evaluated_at);
CREATE INDEX idx_gate_result_rule ON gate_result (gate_rule_id);

CREATE TABLE rag_corpus (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(128) NOT NULL,
    description VARCHAR(500),
    builtin BOOLEAN NOT NULL DEFAULT FALSE,
    chunk_size INT NOT NULL DEFAULT 260,
    chunk_overlap INT NOT NULL DEFAULT 40,
    embedding_provider_id BIGINT NULL,
    embedding_model VARCHAR(128) NULL,
    document_count INT NOT NULL DEFAULT 0,
    chunk_count INT NOT NULL DEFAULT 0,
    indexed_at DATETIME NULL,
    created_at DATETIME NOT NULL,
    updated_at DATETIME NOT NULL,
    CONSTRAINT uk_rag_corpus_name UNIQUE (name)
);

CREATE TABLE rag_chunk (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    corpus_id BIGINT NOT NULL,
    doc_id VARCHAR(64) NOT NULL,
    chunk_key VARCHAR(96) NOT NULL,
    title VARCHAR(200) NOT NULL,
    content LONGTEXT NOT NULL,
    char_count INT NOT NULL,
    embedding_json LONGTEXT NULL,
    embedding_dim INT NULL,
    created_at DATETIME NOT NULL,
    CONSTRAINT uk_rag_chunk_corpus_key UNIQUE (corpus_id, chunk_key)
);

CREATE INDEX idx_rag_chunk_corpus_doc ON rag_chunk (corpus_id, doc_id);
