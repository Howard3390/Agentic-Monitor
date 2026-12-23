import { marked } from 'marked'
import DOMPurify from 'dompurify'

marked.setOptions({ gfm: true, breaks: true })

/** 把模型回答（Markdown）渲染为经过消毒的 HTML，避免 XSS。 */
export function renderMarkdown(text) {
  if (!text) {
    return ''
  }
  const raw = marked.parse(String(text))
  return DOMPurify.sanitize(raw)
}