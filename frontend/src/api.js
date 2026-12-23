/** 后端 REST API 封装：错误统一为 Error(message, status, errorCode, taskId)。 */
async function request(path, options = {}) {
  const headers = { 'Content-Type': 'application/json; charset=utf-8', ...(options.headers || {}) }
  let response
  try {
    response = await fetch(path, { ...options, headers })
  } catch (networkError) {
    const error = new Error('无法连接后端服务，请确认 127.0.0.1:8082 已启动')
    error.errorCode = 'network_error'
    throw error
  }
  const text = await response.text()
  let data = null
  try {
    data = text ? JSON.parse(text) : null
  } catch {
    data = null
  }
  if (!response.ok) {
    const error = new Error((data && data.message) || `请求失败（HTTP ${response.status}）`)
    error.status = response.status
    error.errorCode = data && data.errorCode
    error.taskId = data && data.taskId
    throw error
  }
  return data
}

export const api = {
  meta: () => request('/api/meta'),
  assets: () => request('/api/assets'),
  createTask: (question, sessionId) => request('/api/tasks', {
    method: 'POST',
    body: JSON.stringify(sessionId ? { question, sessionId } : { question })
  }),
  getTask: (taskId) => request(`/api/tasks/${encodeURIComponent(taskId)}`),
  cancelTask: (taskId) => request(`/api/tasks/${encodeURIComponent(taskId)}/cancel`, { method: 'POST' }),
  observations: (asset, limit = 20) => {
    const params = new URLSearchParams({ limit: String(limit) })
    return request(`/api/assets/${encodeURIComponent(asset)}/observations?${params.toString()}`)
  },
  probe: (asset, kind) => request(`/api/assets/${encodeURIComponent(asset)}/probes/${kind}`, { method: 'POST' })
}

export const TERMINAL_STATUSES = ['SUCCESS', 'FAILED', 'TIMEOUT', 'CANCELLED']

export function isTerminal(status) {
  return TERMINAL_STATUSES.includes(status)
}

export const STATUS_LABELS = {
  QUEUED: '排队中',
  RUNNING: '执行中',
  SUCCESS: '已完成',
  FAILED: '失败',
  TIMEOUT: '超时',
  CANCELLED: '已取消'
}

/** ISO UTC 时间 → "YYYY-MM-DD HH:mm:ss UTC"。 */
export function formatUtc(iso) {
  if (!iso) {
    return '—'
  }
  return String(iso).replace('T', ' ').replace('Z', ' UTC')
}

/** 仅取 HH:mm:ss（UTC），用于时间线。 */
export function formatClock(iso) {
  if (!iso) {
    return ''
  }
  const match = String(iso).match(/T(\d{2}:\d{2}:\d{2})/)
  return match ? match[1] : String(iso)
}

export function formatDuration(ms) {
  if (ms === null || ms === undefined) {
    return '—'
  }
  const value = Number(ms)
  if (value < 1000) {
    return `${value} ms`
  }
  return `${(value / 1000).toFixed(2)} s`
}

export function formatBytesText(value) {
  return value === null || value === undefined || value === '' ? '—' : String(value)
}

export function formatNumber(value, digits = 0) {
  if (value === null || value === undefined || Number.isNaN(Number(value))) {
    return '—'
  }
  const number = Number(value)
  return digits > 0 ? number.toFixed(digits) : String(number)
}

export function sourceLabel(source) {
  if (source === 'DIRECT') {
    return '直接探测'
  }
  if (source === 'AGENT') {
    return '对话采集'
  }
  return source || '—'
}
