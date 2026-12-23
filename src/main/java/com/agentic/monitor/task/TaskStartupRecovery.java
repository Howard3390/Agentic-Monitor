package com.agentic.monitor.task;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.time.Instant;

/** 应用启动时把上次进程遗留的 QUEUED/RUNNING 任务标记为 FAILED（app_restart）。 */
@Component
public class TaskStartupRecovery implements ApplicationRunner {

    private final TaskRepository taskRepository;

    public TaskStartupRecovery(TaskRepository taskRepository) {
        this.taskRepository = taskRepository;
    }

    @Override
    public void run(ApplicationArguments args) {
        taskRepository.markInterrupted(Instant.now());
    }
}