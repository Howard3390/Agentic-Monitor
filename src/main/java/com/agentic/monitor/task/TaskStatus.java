package com.agentic.monitor.task;

/** 任务状态：QUEUED → RUNNING → SUCCESS / FAILED / TIMEOUT / CANCELLED。 */
public enum TaskStatus {
    QUEUED,
    RUNNING,
    SUCCESS,
    FAILED,
    TIMEOUT,
    CANCELLED;

    public boolean terminal() {
        return this == SUCCESS || this == FAILED || this == TIMEOUT || this == CANCELLED;
    }
}