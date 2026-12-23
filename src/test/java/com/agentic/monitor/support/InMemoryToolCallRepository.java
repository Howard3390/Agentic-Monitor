package com.agentic.monitor.support;

import com.agentic.monitor.task.ToolCallRecord;
import com.agentic.monitor.task.ToolCallRepository;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 测试用内存工具调用记录仓储：(taskId, callId) 唯一。 */
public class InMemoryToolCallRepository implements ToolCallRepository {

    private final Map<String, ToolCallRecord> records = new LinkedHashMap<>();

    @Override
    public synchronized boolean insert(ToolCallRecord record) {
        String key = record.taskId() + "\u0000" + record.callId();
        if (records.containsKey(key)) {
            return false;
        }
        records.put(key, record);
        return true;
    }

    @Override
    public synchronized List<ToolCallRecord> findByTaskId(String taskId) {
        List<ToolCallRecord> result = new ArrayList<>();
        for (ToolCallRecord record : records.values()) {
            if (record.taskId().equals(taskId)) {
                result.add(record);
            }
        }
        return result;
    }

    @Override
    public synchronized int countByTaskId(String taskId) {
        return findByTaskId(taskId).size();
    }
}