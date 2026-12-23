<script setup>
import { computed } from 'vue'
import { formatUtc, sourceLabel } from '../api.js'

const props = defineProps({
  observation: { type: Object, required: true }
})

const ok = computed(() => props.observation.ok === true)
const status = computed(() => props.observation.status || {})
const databases = computed(() => props.observation.databases || [])
const tables = computed(() => props.observation.tables || [])
const views = computed(() => props.observation.views || [])
const warnings = computed(() => props.observation.warnings || [])
const hasCatalog = computed(() => props.observation.database_count !== undefined && props.observation.database_count !== null)

function percent(value) {
  return value === null || value === undefined ? '—' : `${value}%`
}

function dash(value) {
  return value === null || value === undefined || value === '' ? '—' : value
}
</script>

<template>
  <section class="obs-card">
    <div class="obs-card-head">
      <h3>MySQL</h3>
      <span class="pill" :class="ok ? 'ok' : 'fail'">{{ ok ? '成功' : '失败' }}</span>
    </div>
    <div class="obs-time">
      采样时间：{{ formatUtc(observation.checked_at) }} · 来源：{{ sourceLabel(observation.source) }}
    </div>

    <div v-if="!ok" class="error-box small-box">
      {{ observation.error_code || 'probe_failed' }}：{{ observation.error || '原因未知' }}。采集失败不能据此判断 MySQL 宕机。
    </div>
    <template v-else>
      <div class="metric-row">
        <div class="metric">
          <span class="metric-label">版本</span>
          <span class="metric-value">{{ dash(observation.version) }}</span>
        </div>
        <div class="metric">
          <span class="metric-label">当前连接 / 上限</span>
          <span class="metric-value">{{ dash(status.Threads_connected) }} / {{ dash(observation.max_connections) }}</span>
        </div>
        <div class="metric">
          <span class="metric-label">连接占用率</span>
          <span class="metric-value">{{ percent(observation.connection_usage_percent) }}</span>
        </div>
        <div class="metric">
          <span class="metric-label">缓冲池命中率</span>
          <span class="metric-value">{{ percent(observation.innodb_buffer_pool_hit_percent) }}</span>
        </div>
        <div class="metric">
          <span class="metric-label">缓冲池数据</span>
          <span class="metric-value">{{ dash(observation.innodb_buffer_pool_data_size) }}</span>
        </div>
        <div class="metric">
          <span class="metric-label">运行线程</span>
          <span class="metric-value">{{ dash(status.Threads_running) }}</span>
        </div>
      </div>

      <div class="metric-row">
        <div class="metric">
          <span class="metric-label">运行时间 (秒)</span>
          <span class="metric-value">{{ dash(status.Uptime) }}</span>
        </div>
        <div class="metric">
          <span class="metric-label">累计请求</span>
          <span class="metric-value">{{ dash(status.Questions) }}</span>
        </div>
        <div class="metric">
          <span class="metric-label">累计慢查询</span>
          <span class="metric-value">{{ dash(status.Slow_queries) }}</span>
        </div>
        <div class="metric">
          <span class="metric-label">read_only</span>
          <span class="metric-value">{{ observation.read_only ? '是' : '否' }}</span>
        </div>
      </div>

      <div v-if="observation.metadata_error" class="error-box small-box">
        数据库与表元数据查询失败（{{ observation.metadata_error }}）；实例状态仍可用，空结果不代表业务库为空。
      </div>
      <template v-else-if="hasCatalog">
        <div class="metric-row">
          <div class="metric">
            <span class="metric-label">业务库</span>
            <span class="metric-value">{{ observation.database_count }}</span>
          </div>
          <div class="metric">
            <span class="metric-label">表</span>
            <span class="metric-value">{{ observation.table_count }}</span>
          </div>
          <div class="metric">
            <span class="metric-label">视图</span>
            <span class="metric-value">{{ observation.view_count }}</span>
          </div>
        </div>

        <div class="table-title">业务库汇总</div>
        <div v-if="databases.length === 0" class="empty-inline">当前监控账号未发现可见的业务数据库。</div>
        <div v-else class="table-wrap">
          <table>
            <thead>
              <tr>
                <th>数据库</th>
                <th>表数</th>
                <th>视图数</th>
                <th>估算行数</th>
                <th>数据</th>
                <th>索引</th>
                <th>合计</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="db in databases" :key="db.name">
                <td>{{ db.name }}</td>
                <td>{{ db.table_count }}</td>
                <td>{{ db.view_count }}</td>
                <td>{{ db.estimated_rows }}</td>
                <td>{{ dash(db.data_size) }}</td>
                <td>{{ dash(db.index_size) }}</td>
                <td>{{ dash(db.total_size) }}</td>
              </tr>
            </tbody>
          </table>
        </div>

        <template v-if="tables.length > 0">
          <div class="table-title">表明细（估算值）</div>
          <div class="table-wrap">
            <table>
              <thead>
                <tr>
                  <th>表</th>
                  <th>数据库</th>
                  <th>引擎</th>
                  <th>估算行数</th>
                  <th>数据</th>
                  <th>索引</th>
                  <th>合计</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="table in tables" :key="table.database + '.' + table.name">
                  <td>{{ table.name }}</td>
                  <td>{{ table.database }}</td>
                  <td>{{ dash(table.engine) }}</td>
                  <td>{{ dash(table.estimated_rows) }}</td>
                  <td>{{ dash(table.data_size) }}</td>
                  <td>{{ dash(table.index_size) }}</td>
                  <td>{{ dash(table.total_size) }}</td>
                </tr>
              </tbody>
            </table>
          </div>
        </template>

        <template v-if="views.length > 0">
          <div class="table-title">视图</div>
          <div class="table-wrap">
            <table>
              <thead>
                <tr>
                  <th>数据库</th>
                  <th>视图</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="view in views" :key="view.database + '.' + view.name">
                  <td>{{ view.database }}</td>
                  <td>{{ view.name }}</td>
                </tr>
              </tbody>
            </table>
          </div>
        </template>

        <p v-if="observation.tables_truncated || observation.views_truncated" class="note">
          表或视图明细只展示前 50 项，上方数量为完整统计。
        </p>
        <p class="note">
          行数与库表空间为 InnoDB / information_schema 估算值；容量按十进制 MB/GB 展示；未列出的库表可能不在监控账号授权范围内。
        </p>
      </template>
    </template>

    <ul v-if="warnings.length > 0" class="warnings">
      <li v-for="(warning, index) in warnings" :key="index">{{ warning }}</li>
    </ul>
  </section>
</template>