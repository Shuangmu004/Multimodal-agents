const BLOCK_TAG_RE = /^<(h1|h2|h3|h4|ul|ol|div|img|table|blockquote|pre|p class="img-caption")/
const META_JSON_BLOCK_RE = /VerifiedImageMeta\(JSON\):\s*(\[[\s\S]*?])\s*$/i

const escapeHtml = (s = '') => String(s).replace(/</g, '&lt;').replace(/>/g, '&gt;')

/** 裸 URL / 链接形式 URL 是否应内联为图片（与 ![](url) 行为一致） */
const LIKELY_IMAGE_URL_RE = /\.(png|jpe?g|gif|webp|svg|bmp|ico|avif)(\?|#|\/|$)/i

const isLikelyImageUrl = (url) => {
  if (!url || typeof url !== 'string') return false
  const base = url.trim().split(/[?#]/)[0]
  return LIKELY_IMAGE_URL_RE.test(base)
}

const inlineImgFromUrl = (url) => {
  const u = url.trim()
  return `<img src="${u}" data-retry="0" alt="" class="msg-img-inline" onclick="if(this.classList.contains('img-failed')){window.__retryInlineImage && window.__retryInlineImage(this, '${u}')}else{window.__lightbox && window.__lightbox('${u}')}" onerror="window.__handleInlineImageError && window.__handleInlineImageError(this, '${u}')"/>`
}

const protectCodeBlocks = (text) => {
  const blocks = []
  // Strip outer ```markdown ... ``` wrapper (model wraps whole reply in it)
  let src = String(text).replace(/^```(?:markdown|md)\s*\n([\s\S]*?)\n```\s*$/m, '$1')
  const replaced = src.replace(/```([\s\S]*?)```/g, (_, code) => {
    const idx = blocks.push(code) - 1
    return `@@CODE_BLOCK_${idx}@@`
  })
  return { replaced, blocks }
}

const restoreCodeBlocksAsHtml = (text, blocks) => {
  let out = text
  blocks.forEach((code, idx) => {
    out = out.replace(`@@CODE_BLOCK_${idx}@@`, `<div class="cb"><pre><code>${escapeHtml(code)}</code></pre></div>`)
  })
  return out
}

const restoreCodeBlocksAsMarkdown = (text, blocks) => {
  let out = text
  blocks.forEach((code, idx) => {
    out = out.replace(`@@CODE_BLOCK_${idx}@@`, `\`\`\`${code}\`\`\``)
  })
  return out
}

const normalizeStructureLayer = (text) => {
  return String(text)
    .replace(/\r\n/g, '\n')
    // Ensure heading lines are on their own line (insert newline before # if preceded by content)
    .replace(/([\u4e00-\u9fa5A-Za-z0-9，。；：！？,.!?）】》”'])\s*(#{1,6}\s*)(?=\s*\S)/g, '$1\n$2')
    .replace(/([^\n])\s*(【\s*#{1,6}\s*)/g, '$1\n$2')
    .replace(/(^\s*#{1,6}[^\n]*)(#{1,6}\s*)/gm, '$1\n$2')
}

const normalizeNoiseLayer = (text) => {
  return String(text)
    .replace(/(^|[\s，。；：！？,.!?()（）【】\[\]{}<>“”''"'])n{1,}\s*(#{1,6}\s*)/gm, '$1$2')
    .replace(/【\s*n{1,}\s*(#{1,6}\s*)/gm, '【$1')
    .replace(/([\u4e00-\u9fa5])n{2,}([\u4e00-\u9fa5A-Za-z0-9])/g, '$1 $2')
    .replace(/([。！？；：）】》”'.,!?;:)\]}>])\s*n{2,}(?=\S)/g, '$1 ')
    .replace(/([\u4e00-\u9fa5])n{1,2}(?=$|[\s，。；：！？,.!?()（）【】\[\]{}<>“”''"'])/g, '$1')
    .replace(/([。！？；：）】》”'.,!?;:)\]}>])\s*n{1,}(?=\s|$)/g, '$1')
    .replace(/(^|[\s，。；：！？,.!?()（）【】\[\]{}<>“”''"'])n{1,}(?=$|[\s，。；：！？,.!?()（）【】\[\]{}<>“”''"'])/g, '$1')
}

const normalizeHeadingCanonical = (text) => {
  return String(text)
    // Convert 【xxx】 on its own line to ## heading (preserve as markdown heading for later rendering)
    .replace(/^\s*【\s*#{1,6}\s*(.+?)\s*】\s*$/gm, '## $1')
    .replace(/^\s*【\s*(.+?)\s*】\s*$/gm, '## $1')
}

const normalizeNonCode = (text) => {
  if (!text) return ''
  return normalizeHeadingCanonical(normalizeNoiseLayer(normalizeStructureLayer(text)))
    .replace(/\n{3,}/g, '\n\n')
}

const sanitizeCaptionClaims = (text) => {
  if (!text) return ''
  return String(text)
    .replace(/\bimage-(\d+)\s*(?=▲\s*图\s*\1)/gi, '')
    .replace(/\bnnimage-(\d+)\s*/gi, '')
    .replace(/\b(n{2,})\s*(?=image-\d+)/gi, '')
    .replace(/(^|\n)\s*▲\s*图\s*(\d+)\s*[：:]\s*(.+?)\s*(?=\n|$)/g, (_, p1, num, caption) => {
      const risky = /(合照|同框|握手|会晤|现场|发布会|签约|颁奖|授勋|与.+(合影|合照))/i.test(caption)
      if (!risky) return `${p1}▲ 图 ${num}：${caption}`
      return `${p1}▲ 图 ${num}：与主题相关的图片`
    })
}

const extractVerifiedImageMeta = (text) => {
  if (!text) return { cleanedText: '', metas: [] }
  const src = String(text)
  const match = src.match(META_JSON_BLOCK_RE)
  if (!match) return { cleanedText: src, metas: [] }

  let metas = []
  try {
    const parsed = JSON.parse(match[1])
    if (Array.isArray(parsed)) {
      metas = parsed
        .map((m) => ({
          id: (m?.id || '').toString().trim(),
          url: (m?.url || '').toString().trim(),
          caption: (m?.caption || '').toString().trim(),
          pass: !!m?.pass,
          facts: Array.isArray(m?.facts) ? m.facts.filter(Boolean).map(String) : []
        }))
        .filter((m) => m.id && m.url && m.pass)
    }
  } catch (_) {
    metas = []
  }

  return {
    cleanedText: src.replace(META_JSON_BLOCK_RE, '').trim(),
    metas
  }
}

const renderBoundImageBlocks = (metas) => {
  if (!Array.isArray(metas) || metas.length === 0) return ''
  const useTiles = metas.length >= 2
  return metas.map((meta) => {
    const url = escapeHtml(meta.url)
    const img =
      `<img src="${url}" data-image-id="${escapeHtml(meta.id)}" data-retry="0" alt="${escapeHtml(meta.id)}" class="msg-img-inline" onclick="if(this.classList.contains('img-failed')){window.__retryInlineImage && window.__retryInlineImage(this, '${url}')}else{window.__lightbox && window.__lightbox('${url}')}" onerror="window.__handleInlineImageError && window.__handleInlineImageError(this, '${url}')"/>`
    return useTiles ? `<div class="msg-img-tile">${img}</div>` : `${img}`
  }).join('\n\n')
}

const hasValidMetaBinding = (metas) => {
  if (!Array.isArray(metas) || metas.length === 0) return false
  const ids = new Set()
  for (const m of metas) {
    if (!m?.id || !m?.url) return false
    if (ids.has(m.id)) return false
    ids.add(m.id)
  }
  return true
}

/** 将连续的多张内联图包成横向滚动图带（单图保持原样） */
const peekImgUnit = (children, i) => {
  const el = children[i]
  if (!el || el.nodeType !== 1) return null
  if (el.classList?.contains('bound-image-group')) return null

  let imgEl = null
  let sourceIsPWrapper = false
  if (el.tagName === 'IMG' && el.classList.contains('msg-img-inline')) {
    imgEl = el
  } else if (el.tagName === 'P' && el.children.length === 1) {
    const inner = el.children[0]
    if (inner.tagName === 'IMG' && inner.classList.contains('msg-img-inline')) {
      imgEl = inner
      sourceIsPWrapper = true
    }
  }
  if (!imgEl) return null

  let next = i + 1
  let captionEl = null
  if (next < children.length) {
    const cand = children[next]
    if (cand.tagName === 'P' && cand.classList.contains('img-caption')) {
      captionEl = cand
      next++
    }
  }
  return { imgEl, captionEl, nextIndex: next, sourceIsPWrapper }
}

const wrapInlineImageStrips = (html) => {
  if (!html || typeof DOMParser === 'undefined') return html
  try {
    const doc = new DOMParser().parseFromString(`<div class="msg-md-root">${html}</div>`, 'text/html')
    const root = doc.body.querySelector('.msg-md-root')
    if (!root) return html

    const children = Array.from(root.children)
    const out = doc.createElement('div')
    out.className = 'msg-md-root'

    let i = 0
    while (i < children.length) {
      const el = children[i]
      if (el.classList?.contains('bound-image-group')) {
        out.appendChild(el.cloneNode(true))
        i++
        continue
      }

      if (!peekImgUnit(children, i)) {
        out.appendChild(el.cloneNode(true))
        i++
        continue
      }

      const units = []
      let j = i
      while (j < children.length) {
        const u = peekImgUnit(children, j)
        if (!u) break
        units.push(u)
        j = u.nextIndex
      }

      if (units.length >= 2) {
        const strip = doc.createElement('div')
        strip.className = 'msg-img-strip'
        strip.setAttribute('role', 'group')
        strip.setAttribute('aria-label', '图片组')
        for (const u of units) {
          const tile = doc.createElement('div')
          tile.className = 'msg-img-tile'
          tile.appendChild(u.imgEl.cloneNode(true))
          if (u.captionEl) tile.appendChild(u.captionEl.cloneNode(true))
          strip.appendChild(tile)
        }
        out.appendChild(strip)
        i = j
      } else {
        const u = units[0]
        if (u.sourceIsPWrapper) {
          out.appendChild(children[i].cloneNode(true))
        } else {
          out.appendChild(u.imgEl.cloneNode(true))
        }
        if (u.captionEl) out.appendChild(u.captionEl.cloneNode(true))
        i = u.nextIndex
      }
    }

    return out.innerHTML
  } catch (_) {
    return html
  }
}

export const normalizeTerminalNoise = (raw) => {
  if (!raw) return ''
  const { replaced, blocks } = protectCodeBlocks(String(raw))
  const normalized = normalizeNonCode(replaced)
  return restoreCodeBlocksAsMarkdown(normalized, blocks).trim()
}

const sanitizePureText = (text) => {
  if (!text) return ''
  return String(text)
    .replace(/!\[[^\]]*]\([^)]+\)/g, '')
    .replace(/^\s*\*?\s*▲\s*图\s*\d+\s*[：:].*\*?\s*$/gmi, '')
    .replace(/^\s*\*?\s*图\s*\d+\s*[：:].*\*?\s*$/gmi, '')
    .replace(/^\s*\*[^\n]*图\s*\d+[^\n]*\*\s*$/gmi, '')
    .replace(META_JSON_BLOCK_RE, '')
    .replace(/\n{3,}/g, '\n\n')
    .trim()
}

const reflowParagraphs = (text) => {
  const lines = String(text || '').split('\n')
  const blocks = []
  let paragraph = ''

  const flushParagraph = () => {
    if (!paragraph.trim()) return
    blocks.push(paragraph.trim())
    paragraph = ''
  }

  const isHeadingLine = (line) => /^【.+】$/.test(line)
  const isStructuralLine = (line) => /^(?:-|\*|\d+\.)\s+.+/.test(line) || /^>\s*.+/.test(line) || /^\|.*\|$/.test(line)

  for (const raw of lines) {
    const line = (raw || '').trim()
    if (!line) {
      flushParagraph()
      continue
    }
    if (isHeadingLine(line)) {
      flushParagraph()
      blocks.push(line)
      continue
    }
    if (isStructuralLine(line)) {
      flushParagraph()
      blocks.push(line)
      continue
    }
    paragraph = paragraph ? `${paragraph} ${line}` : line
  }
  flushParagraph()
  return blocks.join('\n\n').replace(/\n{3,}/g, '\n\n').trim()
}

export const normalizeStreamingText = (raw) => {
  if (!raw) return ''
  const { cleanedText } = extractVerifiedImageMeta(String(raw))
  const { replaced, blocks } = protectCodeBlocks(cleanedText)
  const normalized = normalizeNonCode(replaced).trim()
  return restoreCodeBlocksAsMarkdown(normalized, blocks)
}

export const normalizeFinalText = (raw) => {
  if (!raw) return ''
  const { cleanedText } = extractVerifiedImageMeta(String(raw))
  const { replaced, blocks } = protectCodeBlocks(cleanedText)
  const normalized = reflowParagraphs(normalizeNonCode(replaced))
  return restoreCodeBlocksAsMarkdown(normalized, blocks)
}

export const normalizePureTextOutput = (raw) => {
  if (!raw) return ''
  const { cleanedText } = extractVerifiedImageMeta(String(raw))
  const { replaced, blocks } = protectCodeBlocks(cleanedText)
  const normalized = sanitizePureText(reflowParagraphs(normalizeNonCode(replaced)))
  return restoreCodeBlocksAsMarkdown(normalized, blocks)
}

export const renderMessageMarkdown = (content, cardRegex) => {
  if (!content) return ''
  cardRegex.lastIndex = 0

  const { cleanedText, metas } = extractVerifiedImageMeta(String(content))

  const cleaned = normalizeFinalText(
    sanitizeCaptionClaims(
      cleanedText
        .replace(/<[^>]*>/g, '')
        .replace(cardRegex, '')
        .trim()
    )
  )

  let h = cleaned
  const { replaced, blocks } = protectCodeBlocks(h)
  h = replaced

  h = h.replace(/`([^`]+)`/g, '<code class="ic">$1</code>')

  // Render markdown headings (# ## ### ####) — preserve level hierarchy
  h = h.replace(/^#{4}\s+(.+)$/gm, '<h4>$1</h4>')
  h = h.replace(/^#{3}\s+(.+)$/gm, '<h3>$1</h3>')
  h = h.replace(/^#{2}\s+(.+)$/gm, '<h2>$1</h2>')
  h = h.replace(/^#{1}\s+(.+)$/gm, '<h1>$1</h1>')
  // Also render 【xxx】 style as h2 (legacy / streamed form)
  h = h.replace(/^【(.+?)】$/gm, '<h2>$1</h2>')

  h = h
    .replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>')
    .replace(/\*([^*]+)\*/g, '<em>$1</em>')

  h = h.replace(/^\s*(▲\s*图?\s*\d+\s*[：:].+)$/gm, '\n\n<p class="img-caption">$1</p>\n\n')

  h = h.replace(/^\|(.+)\|$/gm, '|$1|')
  h = h.replace(/^(\|.+\|)\n\|[-| :]+\|\n((?:\|.+\|\n?)*)/gm, (_, header, body) => {
    const th = header.split('|').filter(s => s.trim()).map(s => `<th>${s.trim()}</th>`).join('')
    const rows = body.trim().split('\n').map(row => {
      const tds = row.split('|').filter(s => s.trim()).map(s => `<td>${s.trim()}</td>`).join('')
      return `<tr>${tds}</tr>`
    }).join('')
    return `<div class="md-table-wrap"><table class="md-table"><thead><tr>${th}</tr></thead><tbody>${rows}</tbody></table></div>`
  })

  h = h.replace(/!\[([^\]]*)\]\(([^)]+)\)/g, (_, alt, url) =>
    `<img src="${url.trim()}" data-retry="0" alt="${alt}" class="msg-img-inline" onclick="if(this.classList.contains('img-failed')){window.__retryInlineImage && window.__retryInlineImage(this, '${url.trim()}')}else{window.__lightbox && window.__lightbox('${url.trim()}')}" onerror="window.__handleInlineImageError && window.__handleInlineImageError(this, '${url.trim()}')"/>`
  )

  h = h.replace(/(<p class="img-caption">[\s\S]*?<\/p>)\s*(<img[^>]*class="msg-img-inline"[^>]*>)/g, '$2\n$1')

  h = h.replace(/\[([^\]]+)\]\(([^)]+)\)/g, (_, text, url) => {
    const u = url.trim()
    if (isLikelyImageUrl(u)) {
      const alt = escapeHtml(text)
      return `<img src="${u}" data-retry="0" alt="${alt}" class="msg-img-inline" onclick="if(this.classList.contains('img-failed')){window.__retryInlineImage && window.__retryInlineImage(this, '${u}')}else{window.__lightbox && window.__lightbox('${u}')}" onerror="window.__handleInlineImageError && window.__handleInlineImageError(this, '${u}')"/>`
    }
    return `<a href="${u}" target="_blank" rel="noopener" class="md-link">${text}</a>`
  })

  h = h.replace(/(?<!["'=(])https?:\/\/[^\s<>"'，。、]+/g, (url) =>
    isLikelyImageUrl(url)
      ? inlineImgFromUrl(url)
      : `<a href="${url}" target="_blank" rel="noopener" class="md-link">${url}</a>`
  )

  h = h.replace(/^(?:-|\*)\s+(.+)$/gm, '<li>$1</li>')
  h = h.replace(/^\d+\.\s+(.+)$/gm, '<li>$1</li>')
  h = h.replace(/(<li>.*?<\/li>\n?)+/gs, m => `<ul>${m}</ul>`)

  h = restoreCodeBlocksAsHtml(h, blocks)

  const parts = h.split(/\n{2,}/).map(s => s.trim()).filter(Boolean)
  let bodyHtml = parts.map(seg => {
    if (BLOCK_TAG_RE.test(seg)) return seg
    return `<p>${seg}</p>`
  }).join('')

  const boundImageHtml = hasValidMetaBinding(metas) ? renderBoundImageBlocks(metas) : ''
  if (boundImageHtml) {
    const boundCls = metas.length >= 2 ? 'bound-image-group msg-img-strip' : 'bound-image-group'
    bodyHtml = `${bodyHtml}<div class="${boundCls}">${boundImageHtml}</div>`
  }

  return wrapInlineImageStrips(bodyHtml)
}
