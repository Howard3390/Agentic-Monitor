package com.agentic.monitor.task;

import java.util.List;

/** 工具调用记录仓储：(task_id, call_id) 唯一，避免同一调用标识重复记录。 */
public interface ToolCallRepository {

    /** 插入一条记录；若同一任务同一 callId 已存在则返回 false。 */
    boolean insert(ToolCallRecord record);

    List<ToolCallRecord> findByTaskId(String taskId);

    int countByTaskId(String taskId);
}