<script setup>
import { computed } from 'vue'
import { formatUtc, sourceLabel } from '../api.js'

const props = defineProps({
  observation: { type: Object, required: true }
})

const ok = computed(() => props.observation.ok === true)
const cpu = computed(() => props.observation.cpu || {})
const memory = computed(() => props.observation.memory || {})
const disks = computed(() => props.observation.disks || [])
const interfaces = computed(() => props.observation.interfaces || [])
const warnings = computed(() => props.observation.warnings || [])

function percent(value) {
  return value === null || value === undefined ? '—' : `${value}%`
}
</script>

<template>
  <section class="obs-card">
    <div class="obs-card-head">
      <h3>主机 · SNMP</h3>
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
          <span class="metric-label">CPU 使用率</span>
          <span class="metric-value">{{ percent(cpu.utilization_percent) }}</span>
        </div>
        <div class="metric">
          <span class="metric-label">可用内存</span>
          <span class="metric-value">{{ memory.available_size || '—' }}</span>
        </div>
        <div class="metric">
          <span class="metric-label">总内存</span>
          <span class="metric-value">{{ memory.total_size || '—' }}</span>
        </div>
      </div>

      <div class="table-title">分区</div>
      <div v-if="disks.length === 0" class="empty-inline">未发现分区</div>
      <div v-else class="table-wrap">
        <table>
          <thead>
            <tr>
              <th>挂载点</th>
              <th>剩余容量</th>
              <th>已用率</th>
              <th>inode 使用率</th>
              <th>来源</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="disk in disks" :key="disk.index + '-' + disk.path">
              <td>{{ disk.path }}</td>
              <td>{{ disk.available_size || '—' }}</td>
              <td>{{ percent(disk.used_percent) }}</td>
              <td>{{ disk.inode_used_percent === null || disk.inode_used_percent === undefined ? '不可用' : percent(disk.inode_used_percent) }}</td>
              <td>{{ disk.source }}</td>
            </tr>
          </tbody>
        </table>
      </div>

      <div class="table-title">网卡</div>
      <div v-if="interfaces.length === 0" class="empty-inline">没有发现非 loopback 网卡</div>
      <div v-else class="table-wrap">
        <table>
          <thead>
            <tr>
              <th>网卡</th>
              <th>在线</th>
              <th>接收 (B/s)</th>
              <th>发送 (B/s)</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="nic in interfaces" :key="nic.index + '-' + nic.name">
              <td>{{ nic.name }}</td>
              <td>{{ nic.up ? '是' : '否' }}</td>
              <td>{{ nic.rx_bytes_per_second === null || nic.rx_bytes_per_second === undefined ? '—' : nic.rx_bytes_per_second }}</td>
              <td>{{ nic.tx_bytes_per_second === null || nic.tx_bytes_per_second === undefined ? '—' : nic.tx_bytes_per_second }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <p class="note">容量按十进制 MB/GB 展示；网卡速率来自约一秒内两次累计计数器采样。</p>
    </template>

    <ul v-if="warnings.length > 0" class="warnings">
      <li v-for="(warning, index) in warnings" :key="index">{{ warning }}</li>
    </ul>
  </section>
</template>