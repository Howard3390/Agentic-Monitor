<script setup>
import { computed } from 'vue'
import { STATUS_LABELS, formatDuration, formatUtc, isTerminal } from '../api.js'
import ToolTimeline from './ToolTimeline.vue'
import DiagnosisReport from './DiagnosisReport.vue'

const props = defineProps({
  task: { type: Object, required: true },
  now: { type: Number, default: () => Date.now() }
})
defineEmits(['cancel'])

const view = computed(() => props.task.view)
const status = computed(() => props.task.status || 'QUEUED')
const running = computed(() => status.value === 'QUEUED' || status.value === 'RUNNING')
const statusLabel = computed(() => STATUS_LABELS[status.value] || status.value)
const statusClass = computed(() => `status-${String(status.value).toLowerCase()}`)
const canCancel = computed(() => running.value && !props.task.finished)

const elapsed = computed(() => {
  const stats = view.value && view.value.stats
  if (stats && stats.durationMs !== null && stats.durationMs !== undefined && !running.value) {
    return formatDuration(stats.durationMs)
  }
  const end = props.task.finishedAtMs || props.now
  return formatDuration(Math.max(0, end - props.task.startedAtMs))
})

const terminalError = computed(() => {
  const current = view.value
  if (!current || !isTerminal(current.status)) {
    return null
  }
  if (current.status === 'SUCCESS' || (!current.errorCode && !current.errorMessage)) {
    return null
  }
  return {
    code: current.errorCode || '',
    message: current.errorMessage || (current.status === 'CANCELLED' ? '任务已被取消' : '任务未成功完成')
  }
})

const usageText = computed(() => {
  const current = view.value
  if (!current) {
    return running.value ? '统计中…' : '—'
  }
  const stats = current.stats || {}
  if (stats.usageKnown) {
    return `输入 ${stats.promptTokens} / 输出 ${stats.completionTokens} / 合计 ${stats.totalTokens}`
  }
  return current.demo ? '未知（演示模型不返回 Token 用量）' : '未知（模型未返回 Token 用量）'
})

const kindLabels = {
  snmp_v2c: 'SNMP',
  docker: 'Docker',
  mysql: 'MySQL'
}

function kindLabel(kind) {
  return kindLabels[kind] || kind
}
</script>

<template>
  <div class="task-card" :class="statusClass">
    <div class="task-head">
      <div class="task-head-left">
        <span class="status-chip" :class="statusClass">
          <span v-if="running" class="spinner small"></span>
          {{ statusLabel }}
        </span>
        <span class="task-meta">任务 {{ task.taskId.slice(0, 8) }} · 用时 {{ elapsed }}</span>
      </div>
      <button
        v-if="canCancel"
        type="button"
        class="btn danger small"
        :disabled="task.cancelling"
        @click="$emit('cancel', task)"
      >
        {{ task.cancelling ? '取消中…' : '取消任务' }}
      </button>
    </div>

    <ToolTimeline :events="task.events" />

    <div v-if="task.error" class="error-box">{{ task.error }}</div>

    <div v-if="terminalError" class="error-box">
      <strong>{{ statusLabel }}：</strong>
      <span v-if="terminalError.code">{{ terminalError.code }}</span>
      <span v-if="terminalError.message"> — {{ terminalError.message }}</span>
    </div>

    <DiagnosisReport v-if="view && view.answer" :answer="view.answer" :demo="!!view.demo" />

    <div v-if="view" class="stats-grid">
      <div class="stat">
        <span class="stat-label">任务用时</span>
        <span class="stat-value">{{ formatDuration(view.stats && view.stats.durationMs) }}</span>
      </div>
      <div class="stat">
        <span class="stat-label">模型轮数</span>
        <span class="stat-value">{{ view.rounds }} / 6</span>
      </div>
      <div class="stat">
        <span class="stat-label">工具调用次数</span>
        <span class="stat-value">{{ view.stats ? view.stats.toolCallCount : '—' }}</span>
      </div>
      <div class="stat">
        <span class="stat-label">模型耗时</span>
        <span class="stat-value">{{ formatDuration(view.stats && view.stats.modelDurationMs) }}</span>
      </div>
      <div class="stat wide">
        <span class="stat-label">Token 用量</span>
        <span class="stat-value">{{ usageText }}</span>
      </div>
    </div>

    <div v-if="view && view.observations && view.observations.length > 0" class="obs-refs">
      <div class="obs-refs-title">本次观测引用（采样时间 UTC）</div>
      <div
        v-for="(ref, index) in view.observations"
        :key="index"
        class="obs-ref"
        :class="{ failed: ref.ok === false }"
      >
        {{ ref.display_name || ref.asset }} · {{ kindLabel(ref.kind) }} · {{ formatUtc(ref.checked_at) }} ·
        {{ ref.ok === false ? `失败（${ref.error_code || 'unknown'}）` : '成功' }}
      </div>
    </div>
  </div>
</template>