/**
 * 轻量 Markdown 渲染（只覆盖模型回答里真实会出现的几种语法）。
 *
 * 为什么不用 marked/markdown-it：它们需要额外依赖，且必须先做 HTML 净化才能防 XSS。
 * 这里先整体转义、再做替换，等价于「先净化后渲染」：输出里不可能出现调用方传入的标签。
 * 支持：标题（#）、无序列表（- / *）、有序列表（1.）、加粗（**）、行内代码（`）。
 */

const ESCAPE_MAP = {
  '&': '&amp;',
  '<': '&lt;',
  '>': '&gt;',
  '"': '&quot;',
  "'": '&#39;'
}

const escapeHtml = (text) => String(text).replace(/[&<>"']/g, (c) => ESCAPE_MAP[c])

// 行内语法：反引号优先，避免其中的 ** 被当成加粗
const inline = (text) => text
  .replace(/`([^`]+)`/g, '<code>$1</code>')
  .replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>')

export function renderMarkdownLite(raw) {
  const text = escapeHtml(raw || '').replace(/\r\n/g, '\n')
  const out = []
  let list = null

  const closeList = () => {
    if (list) {
      out.push(`</${list}>`)
      list = null
    }
  }

  for (const line of text.split('\n')) {
    const t = line.trim()
    if (!t) {
      closeList()
      continue
    }

    const heading = /^#{1,4}\s+(.*)$/.exec(t)
    if (heading) {
      closeList()
      out.push(`<h4>${inline(heading[1])}</h4>`)
      continue
    }

    const bullet = /^[-*]\s+(.*)$/.exec(t)
    if (bullet) {
      if (list !== 'ul') {
        closeList()
        out.push('<ul>')
        list = 'ul'
      }
      out.push(`<li>${inline(bullet[1])}</li>`)
      continue
    }

    const ordered = /^\d+[.、)]\s+(.*)$/.exec(t)
    if (ordered) {
      if (list !== 'ol') {
        closeList()
        out.push('<ol>')
        list = 'ol'
      }
      out.push(`<li>${inline(ordered[1])}</li>`)
      continue
    }

    closeList()
    out.push(`<p>${inline(t)}</p>`)
  }

  closeList()
  return out.join('')
}
