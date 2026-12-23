-- live 模式（应用 MySQL，APP_DB_*）建表脚本；可重复执行。
-- 应用写入账号与 MONITOR_MYSQL_* 监控只读账号严格隔离；请使用独立数据库（如 agentic_monitor）。

CREATE TABLE IF NOT EXISTS monitor_task (
    id VARCHAR(64) PRIMARY KEY,
    session_id VARCHAR(64) NOT NULL,
    question TEXT,
    status VARCHAR(16) NOT NULL,
    created_at TIMESTAMP NOT NULL,
    started_at TIMESTAMP NULL,
    finished_at TIMESTAMP NULL,
    model VARCHAR(128),
    rounds INT NOT NULL DEFAULT 0,
    prompt_tokens INT NULL,
    completion_tokens INT NULL,
    total_tokens INT NULL,
    usage_known BOOLEAN NOT NULL DEFAULT FALSE,
    model_duration_ms BIGINT NULL,
    error_code VARCHAR(64) NULL,
    error_message VARCHAR(512) NULL,
    answer MEDIUMTEXT NULL,
    observation_refs TEXT NULL,
    KEY idx_task_session_created (session_id, created_at),
    KEY idx_task_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS monitor_tool_call (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    task_id VARCHAR(64) NOT NULL,
    round INT NOT NULL,
    call_id VARCHAR(128) NOT NULL,
    tool_name VARCHAR(64) NOT NULL,
    asset VARCHAR(128) NULL,
    started_at TIMESTAMP NULL,
    duration_ms BIGINT NULL,
    status VARCHAR(16) NOT NULL,
    error_code VARCHAR(64) NULL,
    summary VARCHAR(512) NULL,
    UNIQUE KEY uk_tool_task_call (task_id, call_id),
    KEY idx_tool_call_task (task_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS monitor_observation (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    asset VARCHAR(128) NOT NULL,
    kind VARCHAR(32) NOT NULL,
    ok BOOLEAN NOT NULL,
    checked_at TIMESTAMP NOT NULL,
    data MEDIUMTEXT NOT NULL,
    warnings TEXT NULL,
    error_code VARCHAR(64) NULL,
    error_message VARCHAR(512) NULL,
    source VARCHAR(16) NULL,
    task_id VARCHAR(64) NULL,
    created_at TIMESTAMP NOT NULL,
    KEY idx_obs_asset_checked (asset, checked_at),
    KEY idx_obs_asset_kind (asset, kind, checked_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;