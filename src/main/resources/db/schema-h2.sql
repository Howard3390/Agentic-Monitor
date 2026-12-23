-- demo 模式（H2，MODE=MySQL）建表脚本；可重复执行。
CREATE TABLE IF NOT EXISTS monitor_task (
    id VARCHAR(64) PRIMARY KEY,
    session_id VARCHAR(64) NOT NULL,
    question TEXT,
    status VARCHAR(16) NOT NULL,
    created_at TIMESTAMP NOT NULL,
    started_at TIMESTAMP,
    finished_at TIMESTAMP,
    model VARCHAR(128),
    rounds INT NOT NULL DEFAULT 0,
    prompt_tokens INT,
    completion_tokens INT,
    total_tokens INT,
    usage_known BOOLEAN NOT NULL DEFAULT FALSE,
    model_duration_ms BIGINT,
    error_code VARCHAR(64),
    error_message VARCHAR(512),
    answer TEXT,
    observation_refs TEXT
);

CREATE INDEX IF NOT EXISTS idx_task_session_created ON monitor_task (session_id, created_at);
CREATE INDEX IF NOT EXISTS idx_task_status ON monitor_task (status);

CREATE TABLE IF NOT EXISTS monitor_tool_call (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    task_id VARCHAR(64) NOT NULL,
    round INT NOT NULL,
    call_id VARCHAR(128) NOT NULL,
    tool_name VARCHAR(64) NOT NULL,
    asset VARCHAR(128),
    started_at TIMESTAMP,
    duration_ms BIGINT,
    status VARCHAR(16) NOT NULL,
    error_code VARCHAR(64),
    summary VARCHAR(512),
    CONSTRAINT uk_tool_task_call UNIQUE (task_id, call_id)
);

CREATE INDEX IF NOT EXISTS idx_tool_call_task ON monitor_tool_call (task_id);

CREATE TABLE IF NOT EXISTS monitor_observation (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    asset VARCHAR(128) NOT NULL,
    kind VARCHAR(32) NOT NULL,
    ok BOOLEAN NOT NULL,
    checked_at TIMESTAMP NOT NULL,
    data TEXT NOT NULL,
    warnings TEXT,
    error_code VARCHAR(64),
    error_message VARCHAR(512),
    source VARCHAR(16),
    task_id VARCHAR(64),
    created_at TIMESTAMP NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_obs_asset_checked ON monitor_observation (asset, checked_at);
CREATE INDEX IF NOT EXISTS idx_obs_asset_kind ON monitor_observation (asset, kind, checked_at);