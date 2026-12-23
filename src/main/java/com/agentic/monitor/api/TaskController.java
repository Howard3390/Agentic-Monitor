package com.agentic.monitor.api;

import com.agentic.monitor.task.TaskAccepted;
import com.agentic.monitor.task.TaskService;
import com.agentic.monitor.task.TaskView;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/tasks")
public class TaskController {

    private final TaskService taskService;

    public TaskController(TaskService taskService) {
        this.taskService = taskService;
    }

    @PostMapping
    public ResponseEntity<TaskAccepted> create(@Valid @RequestBody CreateTaskRequest request) {
        TaskAccepted accepted = taskService.submit(request.question().strip(), request.sessionId());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(accepted);
    }

    @GetMapping("/{taskId}")
    public TaskView get(@PathVariable String taskId) {
        return taskService.getView(taskId);
    }

    @GetMapping(value = "/{taskId}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter events(@PathVariable String taskId) {
        return taskService.subscribe(taskId);
    }

    @PostMapping("/{taskId}/cancel")
    public TaskView cancel(@PathVariable String taskId) {
        return taskService.cancel(taskId);
    }
}