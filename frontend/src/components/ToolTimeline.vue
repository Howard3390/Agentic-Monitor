<script setup>
import { formatClock, formatUtc } from '../api.js'

defineProps({
  events: { type: Array, default: () => [] }
})

const LABELS = {
  'task.started': '任务开始',
  'skill.loaded': '技能加载',
  'tool.started': '工具开始',
  'tool.completed': '工具完成',
  'tool.failed': '工具失败',
  'task.finished': '任务结束'
}

function eventLabel(type) {
  return LABELS[type] || type
}

function typeClass(type) {
  return String(type || '').replace(/\./g, '-')
}
</script>

<template>
  <div class="timeline">
    <div v-if="events.length === 0" class="timeline-empty">
      <span class="spinner small"></span>
      正在等待任务事件…
    </div>
    <div
      v-for="event in events"
      :key="event.seq"
      class="timeline-item"
      :class="'type-' + typeClass(event.type)"
    >
      <span class="timeline-dot"></span>
      <span class="timeline-time">{{ formatClock(event.timestamp) }}</span>
      <span class="timeline-tag">{{ eventLabel(event.type) }}</span>
      <span class="timeline-summary">{{ event.summary }}</span>
      <span v-if="event.detail && event.detail.duration_ms !== undefined" class="timeline-duration">
        {{ event.detail.duration_ms }} ms
      </span>
      <div
        v-if="event.type === 'tool.completed' && event.detail && event.detail.checked_at"
        class="timeline-sub"
      >
        采样时间（checked_at）：{{ formatUtc(event.detail.checked_at) }}
      </div>
    </div>
  </div>
</template>