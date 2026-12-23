<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { api, isTerminal } from './api.js'
import AssetSidebar from './components/AssetSidebar.vue'
import TaskCard from './components/TaskCard.vue'
import ObservationPanel from './components/ObservationPanel.vue'

const EVENT_TYPES = ['task.started', 'skill.loaded', 'tool.started', 'tool.completed', 'tool.failed', 'task.finished']

const meta = ref(null)
const assets = ref([])
const selectedAsset = ref('')
const bootLoading = ref(true)
const bootError = ref('')

const sessionId = ref(null)
const messages = ref([])
const input = ref('')
const submitting = ref(false)
const now = ref(Date.now())
const scrollBox = ref(null)

const observations = ref([])
const observationsDisplayName = ref('')
const observationsLoading = ref(false)
const observationsError = ref('')
const probing = ref('')
const probeError = ref('')

let ticker = null
let messageSeq = 0
const streams = new Map()

const selectedAssetConfig = computed(
  () => assets.value.find((item) => item.name === selectedAsset.value) || null
)

const suggestions = [
  { asset: 'example-linux', text: '检查示例主机的 MySQL 连接情况' },
  { asset: 'example-fallback', text: '检查示例主机 example-fallback 的分区情况' },
  { asset: 'example-slow', text: '检查 example-slow 的 Docker 容器' },
  { asset: 'example-slow', text: '对 example-slow 做全面综合检查（可取消演示）' },
  { asset: 'example-fallback', text: '查看 example-fallback 的历史观测' },
  { asset: 'example-linux', text: '目前监控了哪些资产？' }
]

function nextId() {
  return `msg-${++messageSeq}`
}

function scrollToBottom() {
  nextTick(() => {
    const element = scrollBox.value
    if (element) {
      element.scrollTop = element.scrollHeight
    }
  })
}

async function loadBoot() {
  bootLoading.value = true
  bootError.value = ''
  try {
    const [metaData, assetData] = await Promise.all([api.meta(), api.assets()])
    meta.value = metaData
    assets.value = assetData.assets || []
    if (!selectedAsset.value && assets.value.length > 0) {
      selectedAsset.value = assets.value[0].name
    }
  } catch (error) {
    bootError.value = error.message
  } finally {
    bootLoading.value = false
  }
}

async function loadObservations() {
  const asset = selectedAsset.value
  if (!asset) {
    observations.value = []
    return
  }
  observationsLoading.value = true
  observationsError.value = ''
  try {
    const data = await api.observations(asset, 20)
    if (selectedAsset.value !== asset) {
      return
    }
    observations.value = data.observations || []
    observationsDisplayName.value = data.display_name || asset
  } catch (error) {
    if (selectedAsset.value === asset) {
      observationsError.value = `读取已保存观测失败：${error.message}`
    }
  } finally {
    observationsLoading.value = false
  }
}

async function runProbe(kind) {
  const asset = selectedAsset.value
  if (!asset || probing.value) {
    return
  }
  probing.value = kind
  probeError.value = ''
  try {
    const result = await api.probe(asset, kind)
    if (result && result.ok === false) {
      probeError.value = `探测返回失败结果：${result.error_code || 'probe_failed'}${result.error ? ' — ' + result.error : ''}`
    }
  } catch (error) {
    const code = error.errorCode ? `（${error.errorCode}）` : ''
    probeError.value = `探测未执行：${error.message}${code}`
  } finally {
    probing.value = ''
    await loadObservations()
  }
}

function closeStream(entry) {
  const source = streams.get(entry.id)
  if (source) {
    source.close()
    streams.delete(entry.id)
  }
}

function onTaskFinished() {
  // 任务结束只刷新已保存观测（GET），不会触发新的采集
  loadObservations()
}

function ingestEvent(entry, event) {
  if (!event || typeof event.seq !== 'number' || event.seq <= entry.seqSeen) {
    return
  }
  entry.seqSeen = event.seq
  entry.events.push(event)
  if (event.type === 'task.started') {
    if (entry.status === 'QUEUED') {
      entry.status = 'RUNNING'
    }
  }
  if (event.type === 'task.finished') {
    const detail = event.detail || {}
    if (detail.status) {
      entry.status = detail.status
    }
    entry.finished = true
    entry.finishedAtMs = Date.now()
    closeStream(entry)
    onTaskFinished()
    refreshTask(entry)
  }
  scrollToBottom()
}

function applyView(entry, view) {
  if (!view) {
    return
  }
  entry.view = view
  if (view.status) {
    entry.status = view.status
  }
  if (Array.isArray(view.events) && view.events.length > 0) {
    const bySeq = new Map(entry.events.map((item) => [item.seq, item]))
    for (const item of view.events) {
      if (!bySeq.has(item.seq)) {
        bySeq.set(item.seq, item)
      }
    }
    entry.events = [...bySeq.values()].sort((left, right) => left.seq - right.seq)
    for (const item of entry.events) {
      if (item.seq > entry.seqSeen) {
        entry.seqSeen = item.seq
      }
    }
  }
  if (isTerminal(view.status)) {
    const wasFinished = entry.finished
    entry.finished = true
    if (!entry.finishedAtMs) {
      entry.finishedAtMs = Date.now()
    }
    closeStream(entry)
    if (!wasFinished) {
      onTaskFinished()
    }
  }
  scrollToBottom()
}

async function refreshTask(entry) {
  try {
    const view = await api.getTask(entry.taskId)
    applyView(entry, view)
  } catch (error) {
    entry.error = `读取任务结果失败：${error.message}`
  }
}

function pollTask(entry) {
  const timer = setInterval(async () => {
    if (entry.finished) {
      clearInterval(timer)
      return
    }
    try {
      const view = await api.getTask(entry.taskId)
      applyView(entry, view)
      if (isTerminal(view.status)) {
        clearInterval(timer)
      }
    } catch (error) {
      clearInterval(timer)
      entry.error = error.message
    }
  }, 500)
}

function attachStream(entry) {
  if (typeof EventSource === 'undefined') {
    pollTask(entry)
    return
  }
  const source = new EventSource(`/api/tasks/${encodeURIComponent(entry.taskId)}/events`)
  streams.set(entry.id, source)
  for (const type of EVENT_TYPES) {
    source.addEventListener(type, (raw) => {
      let event
      try {
        event = JSON.parse(raw.data)
      } catch {
        return
      }
      ingestEvent(entry, event)
    })
  }
  source.onerror = async () => {
    if (entry.finished) {
      closeStream(entry)
      return
    }
    // 连接中断时 EventSource 会自动重连（服务端回放事件并按 seq 去重）；
    // 同时核对一次任务状态，若已终态则关闭连接并应用最终结果。
    try {
      const view = await api.getTask(entry.taskId)
      applyView(entry, view)
    } catch (error) {
      if (error.status === 404) {
        entry.error = error.message
        entry.finished = true
        closeStream(entry)
      }
    }
  }
}

async function send(textOverride) {
  const text = (textOverride !== undefined ? textOverride : input.value).trim()
  if (!text || submitting.value) {
    return
  }
  const assetName = selectedAsset.value
  const question = assetName ? `当前选中资产：${assetName}。${text}` : text
  messages.value.push({ id: nextId(), role: 'user', kind: 'text', text, asset: assetName })
  input.value = ''
  submitting.value = true
  scrollToBottom()
  try {
    const accepted = await api.createTask(question, sessionId.value)
    sessionId.value = accepted.sessionId
    const entry = reactive({
      id: nextId(),
      role: 'assistant',
      kind: 'task',
      taskId: accepted.taskId,
      question,
      status: accepted.status,
      events: [],
      seqSeen: 0,
      view: null,
      error: null,
      cancelling: false,
      finished: false,
      startedAtMs: Date.now(),
      finishedAtMs: null
    })
    messages.value.push(entry)
    attachStream(entry)
    scrollToBottom()
  } catch (error) {
    const code = error.errorCode || 'request_failed'
    messages.value.push({
      id: nextId(),
      role: 'assistant',
      kind: 'error',
      text: error.message,
      errorCode: code
    })
    scrollToBottom()
  } finally {
    submitting.value = false
  }
}

async function cancelTask(entry) {
  if (!entry || entry.finished || entry.cancelling) {
    return
  }
  entry.cancelling = true
  try {
    const view = await api.cancelTask(entry.taskId)
    applyView(entry, view)
  } catch (error) {
    entry.error = `取消失败：${error.message}`
  } finally {
    entry.cancelling = false
  }
}

function useSuggestion(item) {
  selectedAsset.value = item.asset
  input.value = item.text
  send(item.text)
}

function newConversation() {
  for (const source of streams.values()) {
    source.close()
  }
  streams.clear()
  messages.value = []
  sessionId.value = null
  input.value = ''
}

watch(selectedAsset, (name) => {
  probeError.value = ''
  if (name) {
    observations.value = []
    loadObservations()
  }
})

onMounted(() => {
  ticker = setInterval(() => {
    now.value = Date.now()
  }, 250)
  loadBoot()
})

onBeforeUnmount(() => {
  if (ticker) {
    clearInterval(ticker)
  }
  for (const source of streams.values()) {
    source.close()
  }
  streams.clear()
})
</script>

<template>
  <div class="app-shell">
    <header class="topbar">
      <div class="brand">
        <div class="brand-mark">AM</div>
        <div>
          <h1>Agentic Monitor</h1>
          <p>对话式运维诊断平台 · Java / AgentScope</p>
        </div>
      </div>
      <div v-if="meta" class="mode-badge" :class="meta.demo ? 'demo' : 'live'">
        <template v-if="meta.demo">演示模式 · 模拟数据（不连接外网、真实主机或模型）</template>
        <template v-else>live 模式 · 真实模型 {{ meta.model }}</template>
      </div>
    </header>

    <div v-if="bootError" class="banner error">初始化失败：{{ bootError }}</div>
    <div v-else-if="bootLoading" class="banner">正在加载资产清单与运行模式…</div>

    <div class="layout">
      <AssetSidebar
        :assets="assets"
        :selected="selectedAsset"
        :meta="meta"
        @update:selected="selectedAsset = $event"
        @new-conversation="newConversation"
      />

      <main class="chat-panel">
        <div ref="scrollBox" class="chat-scroll">
          <section v-if="messages.length === 0" class="welcome">
            <h2>用中文提问，模型只通过受控只读工具采集实测数据</h2>
            <p>
              每个问题最多 6 轮模型调用；技能需先加载、下一轮才能检查；历史观测仅作对比；刷新页面只读取已保存的历史观测，不会重新采集。
            </p>
            <div class="suggestions">
              <button
                v-for="item in suggestions"
                :key="item.text"
                type="button"
                class="suggestion"
                @click="useSuggestion(item)"
              >
                <span class="suggestion-asset">{{ item.asset }}</span>
                {{ item.text }}
              </button>
            </div>
            <p v-if="meta && meta.demo" class="demo-note">
              当前为离线演示：模型是脚本化假模型，探针返回固定夹具，页面展示的数据均为模拟数据。
            </p>
          </section>

          <template v-for="message in messages" :key="message.id">
            <div v-if="message.role === 'user'" class="message user">
              <div class="bubble user-bubble">
                <div v-if="message.asset" class="asset-tag">资产上下文：{{ message.asset }}</div>
                <div class="user-text">{{ message.text }}</div>
              </div>
            </div>
            <div v-else class="message assistant">
              <div class="avatar">AI</div>
              <div class="assistant-body">
                <div v-if="message.kind === 'error'" class="error-box">
                  请求失败（{{ message.errorCode }}）：{{ message.text }}
                </div>
                <TaskCard v-else :task="message" :now="now" @cancel="cancelTask" />
              </div>
            </div>
          </template>
        </div>

        <div class="composer">
          <div class="composer-box">
            <textarea
              v-model="input"
              rows="2"
              placeholder="询问监控状态，例如：检查示例主机的 MySQL 连接情况"
              :disabled="submitting"
              @keydown.enter.exact.prevent="send()"
            ></textarea>
            <button class="btn primary send-btn" :disabled="submitting || !input.trim()" @click="send()">
              {{ submitting ? '提交中…' : '发送' }}
            </button>
          </div>
          <div class="composer-hint">
            <span v-if="selectedAsset">当前资产：<strong>{{ selectedAsset }}</strong>（会写入问题上下文）</span>
            <span>Enter 发送，Shift+Enter 换行</span>
          </div>
        </div>
      </main>

      <ObservationPanel
        :asset="selectedAsset"
        :asset-config="selectedAssetConfig"
        :display-name="observationsDisplayName"
        :observations="observations"
        :loading="observationsLoading"
        :error="observationsError"
        :probing="probing"
        :probe-error="probeError"
        @refresh="loadObservations"
        @probe="runProbe"
      />
    </div>
  </div>
</template>