<script setup>
import { computed } from 'vue'

const props = defineProps({
  assets: { type: Array, default: () => [] },
  selected: { type: String, default: '' },
  meta: { type: Object, default: null }
})
defineEmits(['update:selected', 'new-conversation'])

const current = computed(() => props.assets.find((item) => item.name === props.selected) || null)
</script>

<template>
  <aside class="sidebar card">
    <div class="section-title">资产选择</div>
    <label class="field-label" for="asset-select">当前资产</label>
    <select
      id="asset-select"
      class="select"
      :value="selected"
      @change="$emit('update:selected', $event.target.value)"
    >
      <option v-for="asset in assets" :key="asset.name" :value="asset.name">
        {{ asset.display_name }} · {{ asset.host }}
      </option>
    </select>

    <div v-if="current" class="asset-card">
      <div class="asset-name">{{ current.display_name }}</div>
      <div class="asset-meta">标识 <code>{{ current.name }}</code> · {{ current.kind }}</div>
      <div class="asset-meta">主机 {{ current.host }}</div>
      <div class="chips">
        <span class="chip">SNMP</span>
        <span v-for="service in current.services" :key="service" class="chip">{{ service }}</span>
      </div>
      <p class="asset-desc">{{ current.description }}</p>
    </div>

    <button class="btn secondary block" type="button" @click="$emit('new-conversation')">开始新对话</button>
    <p class="hint">
      “开始新对话”会清空当前会话上下文并生成新的 sessionId。技能授权与本次实时观测不会跨问题保留。
    </p>
    <p class="hint">提问时会把选中的清单资产名写入问题上下文；模型传入的工具参数仍由服务端严格校验。</p>

    <div v-if="meta" class="sidebar-foot">
      <div>运行模式：{{ meta.demo ? 'demo（离线模拟）' : 'live（真实模型）' }}</div>
      <div>模型：{{ meta.model }}</div>
      <div>任务总超时：{{ meta.taskTimeoutSeconds }} 秒</div>
    </div>
  </aside>
</template>