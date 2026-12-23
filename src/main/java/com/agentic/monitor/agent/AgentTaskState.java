package com.agentic.monitor.agent;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 单任务内的可变状态（每问题新建，绝不跨任务共享）：
 * 已加载技能集合、当前轮冻结的技能快照与模型轮次计数。
 */
public final class AgentTaskState {

    private final Set<String> loadedSkills = new LinkedHashSet<>();
    private Set<String> currentSnapshot = Set.of();
    private int modelCalls = 0;
    private boolean lastRoundHadToolCalls = false;
    private String protocolViolation = null;

    /** 新一轮模型调用开始：轮次 +1 并返回当前轮次（从 1 开始）。 */
    public synchronized int beginModelRound() {
        modelCalls++;
        lastRoundHadToolCalls = false;
        return modelCalls;
    }

    /** 记录本轮模型回复包含工具调用请求（用于判断第六轮是否完成最终回答）。 */
    public synchronized void markToolCallInCurrentRound() {
        lastRoundHadToolCalls = true;
    }

    public synchronized boolean lastRoundHadToolCalls() {
        return lastRoundHadToolCalls;
    }

    /** 模型返回了缺少调用标识/名称的无效工具调用时记录，下一轮模型调用前终止任务。 */
    public synchronized void markProtocolViolation(String message) {
        if (protocolViolation == null) {
            protocolViolation = message;
        }
    }

    public synchronized String protocolViolation() {
        return protocolViolation;
    }

    /** 当前模型轮次（供工具事件/审计记录使用，最小为 1）。 */
    public synchronized int currentRound() {
        return Math.max(1, modelCalls);
    }

    public synchronized int modelCalls() {
        return modelCalls;
    }

    /** 成功加载技能后记入集合；只影响下一轮模型调用的快照。 */
    public synchronized void addLoadedSkill(String skill) {
        if (skill != null && !skill.isBlank()) {
            loadedSkills.add(skill);
        }
    }

    /** 冻结本轮技能快照：同一份快照同时控制模型可见工具与服务端执行权限。 */
    public synchronized Set<String> freezeSnapshot() {
        currentSnapshot = Set.copyOf(loadedSkills);
        return currentSnapshot;
    }

    /** 本轮冻结的快照（工具执行时使用，不会因同轮 load_skill 而提前放行检查工具）。 */
    public synchronized Set<String> currentSnapshot() {
        return currentSnapshot;
    }

    public synchronized Set<String> loadedSkills() {
        return Set.copyOf(loadedSkills);
    }
}