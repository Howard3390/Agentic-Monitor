<script setup>
import { computed } from 'vue'
import SnmpObservation from './SnmpObservation.vue'
import DockerObservation from './DockerObservation.vue'
import MySqlObservation from './MySqlObservation.vue'

const props = defineProps({
  asset: { type: String, default: '' },
  assetConfig: { type: Object, default: null },
  displayName: { type: String, default: '' },
  observations: { type: Array, default: () => [] },
  loading: { type: Boolean, default: false },
  error: { type: String, default: '' },
  probing: { type: String, default: '' },
  probeError: { type: String, default: '' }
})
defineEmits(['refresh', 'probe'])

const latest = computed(() => {
  const byKind = {}
  for (const item of props.observations) {
    if (item && item.kind) {
      byKind[item.kind] = item
    }
  }
  return ['snmp_v2c', 'docker', 'mysql'].map((kind) => byKind[kind]).filter(Boolean)
})

const supportedForSnmp = computed(() => !!props.asset)
</script>

<template>
  <aside class="observations card">
    <div class="obs-head">
      <div>
        <div class="section-title">最近观测</div>
        <div v-if="asset" class="obs-sub">
          {{ displayName || asset }} · 已保存 {{ observations.length }} 条
        </div>
      </div>
      <button class="btn ghost small" type="button" :disabled="loading || !asset" @click="$emit('refresh')">
        {{ loading ? '刷新中…' : '刷新' }}
      </button>
    </div>

    <p class="hint">
      这里只展示已保存的历史观测：每资产最多保留 20 条，按服务（SNMP / Docker / MySQL）取最新一条。刷新页面不会触发新的采集，只有提问或显式点击“立即只读探测”才会采集。
    </p>

    <div v-if="asset && assetConfig" class="probe-row">
      <span class="probe-label">立即只读探测：</span>
      <button
        v-if="supportedForSnmp"
        class="btn ghost small"
        type="button"
        :disabled="!!probing"
        @click="$emit('probe', 'snmp')"
      >
        {{ probing === 'snmp' ? '探测中…' : 'SNMP' }}
      </button>
      <button
        v-if="assetConfig.services.includes('docker')"
        class="btn ghost small"
        type="button"
        :disabled="!!probing"
        @click="$emit('probe', 'docker')"
      >
        {{ probing === 'docker' ? '探测中…' : 'Docker' }}
      </button>
      <button
        v-if="assetConfig.services.includes('mysql')"
        class="btn ghost small"
        type="button"
        :disabled="!!probing"
        @click="$emit('probe', 'mysql')"
      >
        {{ probing === 'mysql' ? '探测中…' : 'MySQL' }}
      </button>
    </div>

    <div v-if="probeError" class="error-box small-box">{{ probeError }}</div>
    <div v-if="error" class="error-box small-box">{{ error }}</div>

    <div v-if="!asset" class="empty-state">请选择资产查看已保存的观测。</div>
    <div v-else-if="loading && observations.length === 0" class="empty-state">
      <span class="spinner small"></span> 正在读取已保存的观测…
    </div>
    <div v-else-if="latest.length === 0" class="empty-state">
      暂无观测记录。在对话中询问该资产的情况，或点击上方“立即只读探测”后，这里会显示最近的采集结果。
    </div>
    <template v-else>
      <div v-for="item in latest" :key="item.kind" class="obs-block">
        <SnmpObservation v-if="item.kind === 'snmp_v2c'" :observation="item" />
        <DockerObservation v-else-if="item.kind === 'docker'" :observation="item" />
        <MySqlObservation v-else-if="item.kind === 'mysql'" :observation="item" />
      </div>
    </template>
  </aside>
</template>