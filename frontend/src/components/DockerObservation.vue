<script setup>
import { computed } from 'vue'
import { formatUtc, sourceLabel } from '../api.js'

const props = defineProps({
  observation: { type: Object, required: true }
})

const ok = computed(() => props.observation.ok === true)
const containers = computed(() => props.observation.containers || [])
const warnings = computed(() => props.observation.warnings || [])

function dash(value) {
  return value === null || value === undefined || value === '' ? '—' : value
}
</script>

<template>
  <section class="obs-card">
    <div class="obs-card-head">
      <h3>Docker</h3>
      <span class="pill" :class="ok ? 'ok' : 'fail'">{{ ok ? '成功' : '失败' }}</span>
    </div>
    <div class="obs-time">
      采样时间：{{ formatUtc(observation.checked_at) }} · 来源：{{ sourceLabel(observation.source) }}
    </div>

    <div v-if="!ok" class="error-box small-box">
      {{ observation.error_code || 'probe_failed' }}：{{ observation.error || '原因未知' }}。采集失败不能据此判断主机宕机。
    </div>
    <template v-else>
      <div class="metric-row">
        <div class="metric">
          <span class="metric-label">Docker 版本</span>
          <span class="metric-value">{{ dash(observation.docker_version) }}</span>
        </div>
        <div class="metric">
          <span class="metric-label">容器总数</span>
          <span class="metric-value">{{ dash(observation.container_count) }}</span>
        </div>
        <div class="metric">
          <span class="metric-label">运行中</span>
          <span class="metric-value">{{ dash(observation.running_count) }}</span>
        </div>
      </div>

      <div class="table-title">容器明细</div>
      <div v-if="containers.length === 0" class="empty-inline">本次查询没有发现容器。</div>
      <div v-else class="table-wrap">
        <table>
          <thead>
            <tr>
              <th>容器</th>
              <th>镜像</th>
              <th>状态</th>
              <th>CPU</th>
              <th>内存</th>
              <th>内存上限</th>
              <th>PIDs</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="container in containers" :key="container.name">
              <td>{{ container.name }}</td>
              <td>{{ dash(container.image) }}</td>
              <td>{{ dash(container.status || container.state) }}</td>
              <td>{{ dash(container.cpu_percent) }}</td>
              <td>{{ dash(container.memory_used_size) }}</td>
              <td>{{ dash(container.memory_limit_size) }}</td>
              <td>{{ dash(container.pids) }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <p v-if="observation.truncated" class="note">容器明细只展示前 50 个，上方数量为完整统计。</p>
      <p class="note">容器资源为 docker stats 单次采样值；内存按十进制 MB/GB 展示。</p>
    </template>

    <ul v-if="warnings.length > 0" class="warnings">
      <li v-for="(warning, index) in warnings" :key="index">{{ warning }}</li>
    </ul>
  </section>
</template>