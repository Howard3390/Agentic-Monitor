package com.agentic.monitor.task;

import java.time.Instant;
import java.util.Optional;

/** 任务表仓储：终态只写入一次（由状态条件保证）。 */
public interface TaskRepository {

    void insert(TaskSnapshot snapshot);

    /** QUEUED → RUNNING；返回是否成功转换。 */
    boolean markRunning(String taskId, Instant startedAt);

    /** 写入终态（仅当当前仍为 QUEUED/RUNNING）；返回是否更新成功。 */
    boolean finish(TaskSnapshot snapshot);

    Optional<TaskSnapshot> findById(String taskId);

    /** 应用重启后把未完成的 QUEUED/RUNNING 任务标记为 FAILED（app_restart），返回更新数量。 */
    int markInterrupted(Instant now);
}