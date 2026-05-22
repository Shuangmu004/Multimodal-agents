<template>
  <ChatLayout
    title="AI 超级智能体"
    placeholder="Ask Gemini AI…"
    model-label="AI Pro"
    :history-list="chatHistory"
    :db-history-list="dbHistoryList"
    :active-session-id="sessionId"
    @send="handleSend"
    @new-chat="newChat"
    @history-click="loadHistory"
  >
    <div class="chat-inner">
      <div v-if="messages.length===0" class="empty">
        <div class="e-logo"><Bot :size="36"/></div>
        <h2>有什么可以帮助你的吗？</h2>
        <p class="empty-hint">支持联网检索、长文、参考来源、图片、地点与多步工具。报告类内容在对话中分节输出，可配合思考过程与引用来源一起查看。</p>
        <div class="chips">
          <span
            v-for="(c, i) in initChips"
            :key="i"
            class="chip"
            :title="c.text"
            @click="handleSend(c.text)"
          >
            <span v-if="chipIcon(c)" class="chip-ic-empty">
              <component :is="chipIcon(c)" :size="15" :stroke-width="1.75" class="chip-svg" />
            </span>
            {{ c.label }}
          </span>
        </div>
      </div>

      <div v-for="(msg, i) in messages" :key="i" class="msg-block">
        <div v-if="msg.isUser" class="user-row">
          <div class="user-bubble">
            <img v-if="msg.imageUrl" :src="msg.imageUrl" class="user-bubble-img"/>
            <span>{{ msg.content }}</span>
          </div>
        </div>

        <div v-else class="ai-row">
          <div class="ai-ic"><Sparkles :size="13"/></div>
          <div class="ai-body">
            <details
              v-if="msg.steps && msg.steps.length"
              class="steps"
              :open="msg.stepsOpen !== false"
              @toggle="onStepsToggle(msg, $event)"
            >
              <summary class="steps-summary">
                <Loader2 v-if="thinking && i === messages.length - 1" class="steps-sum-ic steps-sum-ic--spin" :size="16" aria-hidden="true" />
                <CheckCircle2 v-else class="steps-sum-ic steps-sum-ic--ok" :size="16" aria-hidden="true" />
                <span class="steps-sum-title">深度思考</span>
                <ChevronDown class="steps-chevron" :size="16" aria-hidden="true" />
              </summary>
              <p class="steps-lead">思考过程（内部编排步骤，长耗时任务会陆续追加）</p>
              <div class="steps-log-viewer">
                <div v-for="(s, si) in msg.steps" :key="si" class="step">{{ s }}</div>
              </div>
              <p
                v-if="thinking && i === messages.length - 1 && phaseStallSeconds >= 3 && !((msg.content || '').trim())"
                class="steps-stall-hint"
              >
                当前步骤已持续 {{ phaseStallSeconds }} 秒。检索、配图或模型调用仍在服务端执行；此处为真实等待，并非界面卡顿。
              </p>
              <p
                v-else-if="thinking && i === messages.length - 1 && phaseStallSeconds >= 12 && (msg.content || '').trim()"
                class="steps-stall-hint"
              >
                正文输出已持续 {{ phaseStallSeconds }} 秒无新变化，若界面一直停住可检查网络或稍后重试。
              </p>
            </details>

            <div class="md" v-html="renderMd(msg.content)"></div>
            <div
              v-if="thinking && i === messages.length - 1 && !(msg.content || '').trim()"
              class="dots"
              aria-hidden="true"
            ><span></span><span></span><span></span></div>

            <!-- 记忆标签：Agent 主动保存的记忆 -->
            <div v-if="msg.memories && msg.memories.length" class="memory-chips">
              <span
                v-for="(mem, mi) in msg.memories"
                :key="mi"
                class="memory-chip"
              ><Library :size="12" :stroke-width="1.75" class="memory-chip-ic" aria-hidden="true" /> {{ mem }}<span class="memory-close" @click="msg.memories.splice(mi, 1)">×</span></span>
            </div>

            <div v-if="dlUrls(msg.content).length" class="attach-list">
              <button v-for="url in dlUrls(msg.content)" :key="url" class="attach-card" @click="download(url)">
                <Download :size="14"/>
                <span class="attach-name">{{ fileName(url) }}</span>
                <span class="attach-action">下载</span>
              </button>
            </div>

            <div v-if="imgs(msg.content).length" class="img-grid">
              <img v-for="(u, ui) in imgs(msg.content)" :key="ui" :src="u" class="msg-img" @click="onTemplateImageClick($event, u)" @error="handleTemplateImageError($event, u)"/>
    </div>
    
            <div class="acts">
              <button class="act" @click="copy(msg.content)"><Copy :size="12"/></button>
              <button class="act"><ThumbsUp :size="12"/></button>
              <button class="act"><ThumbsDown :size="12"/></button>
            </div>
          </div>
        </div>
      </div>

      <div ref="bottomRef"></div>
    </div>

    <!-- 图片灯箱 -->
    <Teleport to="body">
      <div v-if="lightboxUrl" class="lightbox" @click="lightboxUrl=null">
        <span class="lightbox-close" @click.stop="lightboxUrl=null">×</span>
        <img :src="lightboxUrl" @click.stop />
  </div>
    </Teleport>
  </ChatLayout>
</template>

<script setup>
import { ref, onMounted, onBeforeUnmount, nextTick } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { Bot, Sparkles, Download, Copy, ThumbsUp, ThumbsDown, CheckCircle2, Loader2, ChevronDown, Library } from 'lucide-vue-next'
import ChatLayout from '@/shared/components/chat/ChatLayout.vue'
import { chatWithManus, listChatHistory, getChatHistoryDetail, API_BASE_URL } from '@/api'
import { normalizeStreamingText, normalizeFinalText, normalizePureTextOutput, normalizeTerminalNoise, renderMessageMarkdown } from '@/utils/markdownNormalizer'
import { useChatContentAutoScroll } from '@/composables/useChatContentAutoScroll'
import { SUPER_AGENT_CHIPS } from '@/config/quickActions'
import { getQuickIconComponent } from '@/config/quickActionIcons'

const chipIcon = (c) => (c && c.iconKey ? getQuickIconComponent(c.iconKey) : null)

const router = useRouter()
const route = useRoute()

const messages = ref([])
const thinking = ref(false)
const chatHistory = ref([])
const dbHistoryList = ref([])
const bottomRef = ref(null)
const lightboxUrl = ref(null)
const hasRecoveryInProgress = ref(false)

/** 距离上一次 thinking/chunk 等进度信号的秒数，用于长等待时提示（大厂常见：计时/骨架屏而非伪造打字） */
const phaseStallSeconds = ref(0)
let thinkingStallTimer = null
let thinkingStallEpoch = 0

const bumpThinkingProgress = () => {
  thinkingStallEpoch = Date.now()
  phaseStallSeconds.value = 0
}

const startThinkingStallTimer = () => {
  stopThinkingStallTimer()
  bumpThinkingProgress()
  thinkingStallTimer = window.setInterval(() => {
    if (!thinking.value) return
    phaseStallSeconds.value = Math.floor((Date.now() - thinkingStallEpoch) / 1000)
  }, 1000)
}

const stopThinkingStallTimer = () => {
  if (thinkingStallTimer != null) {
    clearInterval(thinkingStallTimer)
    thinkingStallTimer = null
  }
  phaseStallSeconds.value = 0
}

const openLightbox = (url) => { lightboxUrl.value = url }
const IMAGE_RETRY_MAX = 2

const ensureInlineImageHelpers = () => {
  if (window.__inlineImgHelpersBound) return

  window.__retryInlineImage = (imgEl, rawUrl) => {
    if (!imgEl) return
    const url = String(rawUrl || '').trim()
    const tries = Number(imgEl.dataset.retry || 0)
    if (!url) return
    if (tries >= IMAGE_RETRY_MAX) return
    const next = tries + 1
    imgEl.dataset.retry = String(next)
    imgEl.src = url + (url.includes('?') ? '&' : '?') + '_retry=' + Date.now()
  }

  window.__handleInlineImageError = (imgEl, rawUrl) => {
    if (!imgEl) return
    const url = String(rawUrl || '').trim()
    const tries = Number(imgEl.dataset.retry || 0)
    imgEl.dataset.rawUrl = url

    if (tries < IMAGE_RETRY_MAX) {
      const next = tries + 1
      imgEl.dataset.retry = String(next)
      setTimeout(() => {
        imgEl.src = url + (url.includes('?') ? '&' : '?') + '_retry=' + Date.now()
      }, 320 * next)
      return
    }

    imgEl.classList.add('img-failed')
    imgEl.alt = '图片加载失败，点击重试'
    imgEl.title = '图片加载失败，点击重试'
  }

  window.__inlineImgHelpersBound = true
}

const onTemplateImageClick = (evt, url) => {
  const target = evt?.target
  if (target?.classList?.contains('img-failed')) {
    target.classList.remove('img-failed')
    target.dataset.retry = '0'
    handleTemplateImageError(evt, url)
    return
  }
  openLightbox(url)
}

const handleTemplateImageError = (evt, rawUrl) => {
  const target = evt?.target
  if (!target) return
  const url = String(rawUrl || '').trim()
  const tries = Number(target.dataset.retry || 0)

  target.dataset.rawUrl = url

  if (tries < IMAGE_RETRY_MAX) {
    const next = tries + 1
    target.dataset.retry = String(next)
    setTimeout(() => {
      target.src = url + (url.includes('?') ? '&' : '?') + '_retry=' + Date.now()
    }, 320 * next)
    return
  }

  target.classList.add('img-failed')
  target.alt = '图片加载失败，点击重试'
  target.title = '图片加载失败，点击重试'
}

// 挂载到 window，供 v-html 渲染的内联图片 onclick 调用
window.__lightbox = openLightbox
ensureInlineImageHelpers()

/** 心晴助手会话 ID 前缀；超级智能体历史需排除，避免两套产品共用 list API 时串台 */
const XINQING_SESSION_PREFIX = 'xq_'
const isSuperAgentSession = (sid) => !!sid && !String(sid).startsWith(XINQING_SESSION_PREFIX)

const initSessionId = () => {
  const urlSession = route.query.session ? String(route.query.session) : ''
  if (isSuperAgentSession(urlSession)) return urlSession
  const newId = crypto.randomUUID()
  router.replace({ query: { ...route.query, session: newId } })
  return newId
}
const sessionId = ref(initSessionId())
const initChips = SUPER_AGENT_CHIPS
const { scrollToBottom } = useChatContentAutoScroll()
let es = null

const fetchHistoryList = async () => {
  try {
    const res = await listChatHistory()
    const all = res.data || []
    dbHistoryList.value = all.filter((item) => isSuperAgentSession(item.sessionId))
  } catch (e) {
    console.warn('fetch history list failed', e)
  }
}

/** 与后端心跳一致：多条「（进度）…」只保留一条，避免刷屏 */
function isProgressHeartbeat(text) {
  return /^（进度）/.test(String(text || '').trim())
}

function collapseProgressHeartbeatSteps(lines) {
  const out = []
  let pendingProgress = null
  for (const line of lines) {
    const t = String(line || '').trim()
    if (!t) continue
    if (isProgressHeartbeat(t)) {
      pendingProgress = t
    } else {
      if (pendingProgress != null) {
        out.push(pendingProgress)
        pendingProgress = null
      }
      out.push(t)
    }
  }
  if (pendingProgress != null) out.push(pendingProgress)
  return out
}

function upsertProgressHeartbeat(steps, data) {
  const d = String(data || '').trim()
  if (!d) return
  for (let i = steps.length - 1; i >= 0; i--) {
    if (isProgressHeartbeat(steps[i])) {
      steps[i] = d
      return
    }
  }
  steps.push(d)
}

const normalizeThinkingSteps = (raw) => {
  if (raw == null) return []
  let arr = []
  if (Array.isArray(raw)) {
    arr = raw.filter((t) => t != null && String(t).trim()).map((t) => String(t).trim())
  } else if (typeof raw === 'string') {
    const s = raw.trim()
    if (!s) return []
    try {
      const p = JSON.parse(s)
      if (Array.isArray(p)) arr = p.filter(Boolean).map((t) => String(t).trim())
    } catch {
      /* 非 JSON 则忽略 */
    }
  }
  return collapseProgressHeartbeatSteps(arr)
}

const rowFromHistoryApi = (item) => ({
  content: item.content || '',
  isUser: item.role === 'user',
  steps: normalizeThinkingSteps(item.thinkingSteps),
  stepsOpen: true,
  time: Date.now()
})

const loadHistory = async (h) => {
  if (thinking.value) return
  if (!isSuperAgentSession(h?.sessionId)) return
  if (es) { es.close(); es = null }
  sessionId.value = h.sessionId
  router.push({ query: { ...route.query, session: h.sessionId } })
  messages.value = []
  try {
    const res = await getChatHistoryDetail(h.sessionId)
    const list = res.data || []
    messages.value = list.map(rowFromHistoryApi)
    await nextTick()
    scrollToBottom(true)
  } catch (e) {
    console.warn('load history detail failed', e)
  }
}

// 拦截 [UI_DOWNLOAD_CARD: xxx.pdf] 标签，生成真实下载 URL
const CARD_RE = /\[UI_DOWNLOAD_CARD:\s*([^\]]+)\]/g
const IMG_RE = /(https?:\/\/[^\s"'<>\uff0c\u3002\u3001]+\.(?:jpg|jpeg|png|gif|webp)(?:\?[^\s"'<>\uff0c\u3002\u3001]*)?)/gi

const dlUrls = (c) => {
  if (!c) return []

  // PDF 失败态：不展示下载入口，避免“可下载错觉”
  if (/Error generating PDF|PDF_AUDIT_REJECTED|NOT_FOUND|File not found/i.test(c)) {
    return []
  }

  const results = []

  // 1) 优先解析后端返回的 downloadUrl
  const dlMatch = c.match(/downloadUrl:\s*([^\s\n]+)/i)
  if (dlMatch && dlMatch[1]) {
    results.push(dlMatch[1].trim().replace(/[.,;]+$/, ''))
  }

  // 2) 兼容 UI_DOWNLOAD_CARD
  CARD_RE.lastIndex = 0
  let m
  while ((m = CARD_RE.exec(c)) !== null) {
    const fname = m[1].trim()
    if (fname) results.push('/api/files/download?path=pdf/' + encodeURIComponent(fname))
  }

  const uniqueByName = new Map()
  for (const url of results) {
    const key = fileName(url)
    if (!uniqueByName.has(key)) {
      uniqueByName.set(key, url)
    }
  }

  return Array.from(uniqueByName.values())
}

const fileName = (url) => {
  try {
    const p = url.split('path=')[1]
    if (!p) return '下载文件'
    return decodeURIComponent(p.split('/').pop()) || '下载文件'
  } catch {
    return '下载文件'
  }
}

const imgs = (c) => {
  // 图片统一在 renderMd 中按原文顺序内联渲染，避免与图注顺序错位
  return []
}

const renderMd = (c) => renderMessageMarkdown(c, CARD_RE)

const copy = (t) => {
  CARD_RE.lastIndex = 0
  navigator.clipboard?.writeText(t.replace(/<[^>]*>/g, '').replace(CARD_RE, '').trim())
}

const download = async (url) => {
  try {
    const finalUrl = /^https?:\/\//i.test(url)
      ? url
      : (url.startsWith('/api/') ? url : `${API_BASE_URL}${url}`)
    const a = document.createElement('a')
    a.href = finalUrl
    a.download = fileName(url)
    document.body.appendChild(a)
    a.click()
    setTimeout(() => {
      document.body.removeChild(a)
    }, 120)
  } catch (e) {
    alert(e.message || '下载失败，请稍后重试')
  }
}

const onStepsToggle = (msg, ev) => {
  const el = ev?.target
  if (el && typeof el.open === 'boolean') msg.stepsOpen = el.open
}

function cleanThinkingText(raw) {
  if (!raw) return ''
  let text = String(raw)

  // 保留工具调用明细（工具名 + arguments）
  if (text.includes('调用工具:')) return text.trim()

  // 去掉图标/emoji
  text = text
    .replace(/[\p{Extended_Pictographic}\uFE0F]/gu, '')
    .replace(/执行完毕，?\s*正在整理结果\.{0,3}/g, '执行完成，正在整理结果')
    .replace(/\.{3,}/g, '')

  return normalizeStreamingText(text).trim()
}

function shouldAppendThinkingChunk(steps) {
  if (!steps.length) return false
  const last = steps[steps.length - 1] || ''
  return !/^第\d+步/.test(last)
    && !/^（编排重试）/.test(last)
    && !/^（进度）/.test(last)
    && !last.startsWith('[准备调用工具')
    && !last.includes('调用工具:')
    && !last.includes('执行完成，正在整理结果')
}

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

/** 在已有 base 后，将 delta 以打字机效果写入 steps[stepIndex]（Unicode 安全） */
async function typewriterStepDelta(steps, stepIndex, base, delta) {
  if (delta == null || delta === '') return
  const chars = [...String(delta)]
  const n = chars.length
  const msPerTick = n > 500 ? 3 : n > 200 ? 6 : 11
  const chunkSize = n > 500 ? 4 : n > 200 ? 2 : 1
  let pos = 0
  while (pos < n) {
    const end = Math.min(n, pos + chunkSize)
    steps[stepIndex] = base + chars.slice(0, end).join('')
    pos = end
    await nextTick()
    void scrollToBottom(false)
    await sleep(msPerTick)
  }
  steps[stepIndex] = base + delta
}

async function recoverLatestAssistantIfNoResult(idx, reason = '') {
  if (hasRecoveryInProgress.value) return false
  hasRecoveryInProgress.value = true
  try {
    const sid = sessionId.value
    if (!sid) return false
    const res = await getChatHistoryDetail(sid)
    const list = res?.data || []
    if (!list.length) return false
    const latestAssistant = [...list].reverse().find(item => item && item.role === 'assistant' && (item.content || '').trim())
    if (!latestAssistant) return false
    const recovered = normalizeFinalText(String(latestAssistant.content || '').trim())
    if (!recovered) return false
    messages.value[idx].content = recovered
    return true
  } catch (e) {
    console.warn('recover latest assistant failed', reason, e)
    return false
  } finally {
    hasRecoveryInProgress.value = false
  }
}

const handleSend = (text, imageUrl = '', imageGenMode = 'auto') => {
  if (!text || thinking.value) return
  const urlSession = route.query.session
  if (urlSession && urlSession !== sessionId.value) sessionId.value = urlSession
  messages.value.push({ content: text, imageUrl, isUser: true, time: Date.now() })
  chatHistory.value.unshift(text.slice(0, 22) + (text.length > 22 ? '…' : ''))
  if (chatHistory.value.length > 8) chatHistory.value.pop()
  if (es) es.close()
  thinking.value = true
  startThinkingStallTimer()
  messages.value.push({ content: '', isUser: false, steps: [], memories: [], time: Date.now(), stepsOpen: true })
  const idx = messages.value.length - 1
  let hasResultEvent = false
  let hasAnyPayload = false
  scrollToBottom(true)
  const modeToFlags = (mode) => {
    if (mode === 'off') return { enhancedImage: false, pureText: true, smartDecision: false }
    if (mode === 'on') return { enhancedImage: true, pureText: false, smartDecision: false }
    return { enhancedImage: false, pureText: false, smartDecision: true }
  }
  const flags = modeToFlags(imageGenMode)
  es = chatWithManus(text, sessionId.value, imageUrl, imageGenMode, flags.enhancedImage, flags.pureText, flags.smartDecision)

  /** 思考区打字机队列：避免多条 thinking 在同一帧刷满，看起来像整块模板 */
  let thinkingAnimChain = Promise.resolve()
  const enqueueThinkingAnim = (work) => {
    thinkingAnimChain = thinkingAnimChain.then(work).catch((err) => console.warn('thinking typewriter', err))
  }

  es.addEventListener('chunk', (e) => {
    // 打字机：原样追加 chunk；排版仅由 renderMessageMarkdown 对全文统一 normalizeFinalText（含 reflow），
    // 避免逐段 normalizeStreamingText 与刷新后整段渲染不一致。
    if (e.data) {
      bumpThinkingProgress()
      hasAnyPayload = true
      messages.value[idx].content += e.data
      void scrollToBottom(false)
    }
  })

  es.addEventListener('clear_chunks', () => {
    // 后端检测到工具调用，清空已展示的 chunk 中间态，避免计划描述污染主气泡
    messages.value[idx].content = ''
  })

  es.addEventListener('memory_saved', (e) => {
    // Agent 主动保存记忆，在气泡底部显示标签
    if (e.data && e.data.trim()) {
      if (!messages.value[idx].memories) messages.value[idx].memories = []
      messages.value[idx].memories.push(e.data.trim())
    }
  })

  es.addEventListener('thinking_content', (e) => {
    if (e.data) {
      bumpThinkingProgress()
      hasAnyPayload = true
      const cleaned = cleanThinkingText(e.data)
      if (!cleaned) return
      if (isProgressHeartbeat(cleaned)) {
        upsertProgressHeartbeat(messages.value[idx].steps, cleaned)
        nextTick().then(() => void scrollToBottom(false))
        return
      }
      enqueueThinkingAnim(async () => {
        const steps = messages.value[idx].steps
        if (shouldAppendThinkingChunk(steps)) {
          const si = steps.length - 1
          const base = steps[si]
          await typewriterStepDelta(steps, si, base, cleaned)
        } else {
          steps.push('')
          await typewriterStepDelta(steps, steps.length - 1, '', cleaned)
        }
      })
    }
  })

  es.addEventListener('thinking', (e) => {
    if (e.data) {
      bumpThinkingProgress()
      hasAnyPayload = true
      const data = cleanThinkingText(e.data)
      if (!data) return
      const instant =
        data.startsWith('[准备调用工具')
        || data.includes('调用工具:')
        || data.includes('执行完成，正在整理结果')
      if (instant) {
        enqueueThinkingAnim(async () => {
          messages.value[idx].steps.push(data)
          await nextTick()
          void scrollToBottom(false)
        })
        return
      }
      if (isProgressHeartbeat(data)) {
        upsertProgressHeartbeat(messages.value[idx].steps, data)
        nextTick().then(() => void scrollToBottom(false))
        return
      }
      enqueueThinkingAnim(async () => {
        const steps = messages.value[idx].steps
        if (shouldAppendThinkingChunk(steps)) {
          const si = steps.length - 1
          const base = steps[si]
          await typewriterStepDelta(steps, si, base, data)
        } else {
          steps.push('')
          await typewriterStepDelta(steps, steps.length - 1, '', data)
        }
      })
    }
  })

  es.addEventListener('step_start', (e) => {
    // 步骤开始：不显示步骤数字，直接忽略，thinking 事件会自动追加内容
  })

  es.addEventListener('step', (e) => {
    // step 事件：工具执行摘要，追加到思考框
    if (e.data && e.data.trim()) {
      bumpThinkingProgress()
      hasAnyPayload = true
      const data = cleanThinkingText(e.data)
      if (!data) return
      messages.value[idx].steps.push(data)
      void scrollToBottom(false)
    }
  })

  es.addEventListener('result', (e) => {
    hasAnyPayload = true
    hasResultEvent = true
    const rawResult = normalizeFinalText(cleanThinkingText(e.data))

    // 提取并保留下载卡片，主文本始终以 result 覆盖，避免 chunk 中间态污染
    const cardRegex = /\[UI_DOWNLOAD_CARD:\s*([^\]]+)\]/g
    let cardMatch
    const cards = []
    while ((cardMatch = cardRegex.exec(rawResult)) !== null) {
      cards.push(cardMatch[0])
    }

    const normalizedMain = normalizeTerminalNoise(rawResult.replace(cardRegex, '').replace(/<[^>]*>/g, '').trim())
    const mainText = flags.pureText ? normalizePureTextOutput(normalizedMain) : normalizeFinalText(normalizedMain)
    messages.value[idx].content = cards.length > 0
      ? `${mainText}\n${cards.join('\n')}`.trim()
      : mainText

    stopThinkingStallTimer()
    thinking.value = false
    void scrollToBottom(false)
    fetchHistoryList()
  })

  es.addEventListener('error', (e) => {
    hasAnyPayload = true
    if (hasResultEvent) {
      return
    }
    const raw = typeof e?.data === 'string' ? e.data.trim() : ''
    const readable = raw || '服务端处理失败，请稍后重试'
    void recoverLatestAssistantIfNoResult(idx, 'server_error_event').then((recovered) => {
      if (!recovered && !hasResultEvent) {
        messages.value[idx].content = readable
      }
      stopThinkingStallTimer()
      thinking.value = false
      es.__closeReason = 'server_error_event'
      es.close()
    })
  })

  es.onmessage = (e) => {
    // 仅处理结束标记，避免与 chunk/result 命名事件重复渲染
    if (e.data === '[DONE]') {
      stopThinkingStallTimer()
      thinking.value = false
      es.__closeReason = hasResultEvent ? 'result_done' : 'done_compat'
      es.close()
      return
    }
  }

  es.onerror = (err) => {
    const reason = err?.closeReason || 'network_error'
    if (hasResultEvent) {
      stopThinkingStallTimer()
      thinking.value = false
      es.__closeReason = reason
      es.close()
      return
    }

    void recoverLatestAssistantIfNoResult(idx, reason).then((recovered) => {
      if (!recovered && !hasResultEvent) {
        const fallbackMsg = hasAnyPayload
          ? '\n\n（连接已结束，如内容未完整请点击重试）'
          : '网络中断，请检查网络后重试'
        messages.value[idx].content = (messages.value[idx].content || '') + fallbackMsg
      }
      stopThinkingStallTimer()
      thinking.value = false
      es.__closeReason = reason
      es.close()
    })
  }
}

const newChat = () => {
  stopThinkingStallTimer()
  messages.value = []
  const newId = crypto.randomUUID()
  sessionId.value = newId
  router.replace({ query: { session: newId } })
  if (es) es.close()
  void scrollToBottom(true)
}

onMounted(async () => {
  // ESC 键关闭灯箱
  window.addEventListener('keydown', (e) => { if (e.key === 'Escape') lightboxUrl.value = null })
  await fetchHistoryList()
  const urlSession = route.query.session ? String(route.query.session) : ''
  if (urlSession && isSuperAgentSession(urlSession) && urlSession !== sessionId.value) {
    sessionId.value = urlSession
  }
  if (urlSession && isSuperAgentSession(urlSession)) {
    try {
      const res = await getChatHistoryDetail(urlSession)
      const list = res.data || []
      if (list.length > 0) {
        messages.value = list.map(rowFromHistoryApi)
        await nextTick()
        void scrollToBottom(true)
      }
    } catch (e) {
      console.warn('restore session from URL failed', e)
    }
  }
  const init = sessionStorage.getItem('initMsg')
  if (init) { sessionStorage.removeItem('initMsg'); handleSend(init) }
})

onBeforeUnmount(() => {
  stopThinkingStallTimer()
  if (es) es.close()
})
</script>

<style scoped>
.chat-inner{max-width:760px;margin:0 auto;padding:32px 24px 160px;text-align:left}
.empty{display:flex;flex-direction:column;align-items:center;justify-content:center;min-height:calc(100vh - 200px);gap:16px;text-align:center}
.e-logo{width:64px;height:64px;border-radius:50%;background:linear-gradient(135deg,#8c4fff,#0085ff);display:flex;align-items:center;justify-content:center;color:white}
.empty h2{font-size:24px;font-weight:500;color:#1f1f1f}
.empty p,.empty-hint{font-size:13.5px;line-height:1.6;color:#5f6368;max-width:520px;margin:0 auto}
.empty-hint strong{color:#3c4043;font-weight:600}
.chips{display:flex;flex-wrap:wrap;gap:8px;justify-content:center;margin-top:8px}
.chip{
  display:inline-flex;
  align-items:center;
  gap:6px;
  padding:9px 16px 9px 12px;
  background:#f0f4f9;
  border-radius:22px;
  font-size:13px;
  cursor:pointer;
  border:1px solid transparent;
  transition:background .15s,border-color .15s;
  color:#1f1f1f
}
.chip-ic-empty{display:inline-flex;align-items:center;justify-content:center;color:#5f6368}
.chip-svg{display:block}
.chip:hover{background:#e8f0fe;border-color:#c5d8ff}
.memory-chip-ic{display:inline-block;vertical-align:-2px;margin-right:2px;color:#2b6cb0}
.msg-block{margin-bottom:24px}
.user-row{display:flex;justify-content:flex-end}
.user-bubble{background:#f0f4f9;color:#1f1f1f;padding:12px 18px;border-radius:22px 22px 4px 22px;max-width:72%;font-size:15px;line-height:1.65;text-align:left}
.user-bubble-img{display:block;max-width:220px;max-height:160px;border-radius:12px;object-fit:cover;margin-bottom:8px}
.ai-row{display:flex;gap:14px;align-items:flex-start}
.ai-ic{width:28px;height:28px;border-radius:50%;background:linear-gradient(135deg,#8c4fff,#0085ff);display:flex;align-items:center;justify-content:center;color:white;flex-shrink:0;margin-top:3px}
.ai-body{flex:1;min-width:0;text-align:left}
.md{font-size:15px;line-height:1.8;color:#1f1f1f;text-align:left;background:transparent}
.md :deep(h1){font-size:21px;font-weight:700;margin:14px 0 7px}
.md :deep(h2){font-size:18px;font-weight:600;margin:12px 0 6px;color:#1f1f1f}
.md :deep(h3){font-size:16px;font-weight:600;margin:10px 0 5px;color:#333}
.md :deep(h4){font-size:15px;font-weight:600;margin:8px 0 4px;color:#444}
.md :deep(ul){padding-left:22px;margin:7px 0}
.md :deep(li){margin:4px 0;line-height:1.7}
.md :deep(p){margin:5px 0;text-align:left}
.md :deep(.img-caption){margin:6px 0 12px;font-size:13px;line-height:1.6;color:#6b7280;text-align:center}
.md :deep(.cb){background:#1e1e2e;border-radius:10px;padding:14px 18px;margin:12px 0;overflow-x:auto}
.md :deep(.cb pre){margin:0}
.md :deep(.cb code){font-family:Consolas,Monaco,monospace;font-size:13px;color:#cdd6f4;line-height:1.65}
.md :deep(.ic){background:#f0f4f9;padding:1px 6px;border-radius:4px;font-family:monospace;font-size:13px;color:#d63384}
.attach-list{display:flex;flex-direction:column;gap:8px;margin-top:12px}
.attach-card{display:flex;align-items:center;gap:10px;padding:10px 16px;background:#e8f0fe;border:1px solid #c5d8ff;border-radius:12px;cursor:pointer;transition:background .15s;color:#1a73e8;max-width:420px;width:100%}
.attach-card:hover{background:#d2e3fc}
.attach-name{flex:1;font-size:13px;font-weight:500;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;text-align:left}
.attach-action{font-size:12px;color:#5f6368;flex-shrink:0}
.img-grid{display:flex;flex-wrap:wrap;gap:8px;margin-top:10px}
.msg-img{max-width:240px;max-height:180px;border-radius:12px;object-fit:cover;cursor:zoom-in}
.msg-img.img-failed{display:flex;align-items:center;justify-content:center;min-height:84px;padding:10px 12px;background:#f3f4f6;border:1px dashed #cbd5e1;color:#6b7280;font-size:12px;cursor:pointer}
.msg-img-inline{max-width:min(100%, 460px);max-height:300px;border-radius:12px;object-fit:contain;display:block;margin:10px 0;cursor:zoom-in;transition:opacity .15s;box-shadow:0 1px 4px rgba(15,23,42,.06)}
.msg-img-inline.img-failed{min-height:96px;max-height:none;padding:12px 14px;background:#f3f4f6;border:1px dashed #cbd5e1;color:#6b7280;object-fit:unset;cursor:pointer}
.msg-img-inline:hover{opacity:.88}
.md :deep(.msg-img-inline){max-width:min(100%,460px);max-height:300px;width:auto;border-radius:12px;object-fit:contain;display:block;margin:10px 0;cursor:zoom-in}
.md :deep(.msg-img-inline.img-failed){min-height:96px;max-height:none;padding:12px 14px;background:#f3f4f6;border:1px dashed #cbd5e1;color:#6b7280;object-fit:unset;cursor:pointer}
.md :deep(img){max-width:min(100%,460px) !important;max-height:300px;width:auto !important;height:auto;display:block;margin:10px 0;border-radius:12px;object-fit:contain;cursor:zoom-in}
.md :deep(.md-link){color:#1a73e8;text-decoration:none;border-bottom:1px solid rgba(26,115,232,.3);transition:border-color .15s}
.md :deep(.md-link:hover){border-bottom-color:#1a73e8}
/* 图片灯箱遮罩 */
.lightbox{position:fixed;inset:0;background:rgba(0,0,0,.85);z-index:9999;display:flex;align-items:center;justify-content:center;cursor:zoom-out;backdrop-filter:blur(4px)}
.lightbox img{max-width:90vw;max-height:90vh;object-fit:contain;border-radius:8px;box-shadow:0 8px 60px rgba(0,0,0,.6);transition:transform .2s}
.lightbox-close{position:fixed;top:20px;right:24px;color:#fff;font-size:28px;cursor:pointer;opacity:.8;line-height:1;z-index:10000}
.lightbox-close:hover{opacity:1}
.steps{background:#f8fafc;border:1px solid #e2e8f0;border-radius:12px;padding:0;margin-bottom:14px;overflow:hidden}
.steps-summary{cursor:pointer;list-style:none;display:flex;align-items:center;gap:10px;padding:12px 14px;color:#334155;font-size:13px;font-weight:600;user-select:none}
.steps-summary::-webkit-details-marker{display:none}
.steps-sum-title{flex:1;text-align:left}
.steps-sum-ic{flex-shrink:0}
.steps-sum-ic--ok{color:#16a34a}
.steps-sum-ic--spin{color:#6366f1;animation:steps-spin 0.9s linear infinite}
.steps-chevron{color:#94a3b8;flex-shrink:0;transition:transform .2s ease}
.steps[open] .steps-chevron{transform:rotate(180deg)}
.steps-lead{margin:0 14px 10px;padding:0 2px 0 38px;font-size:12px;line-height:1.5;color:#64748b;text-align:left}
.steps-log-viewer{margin:0 10px 12px;padding:12px 14px;max-height:min(52vh,420px);overflow-y:auto;background:#fff;border:1px solid #e2e8f0;border-radius:10px;font-size:12px;line-height:1.75;font-family:'Noto Sans SC',ui-sans-serif,system-ui,sans-serif;color:#475569;white-space:pre-wrap;word-break:break-word;overflow-wrap:anywhere}
@keyframes steps-spin{to{transform:rotate(360deg)}}
.md-table-wrap{width:100%;overflow-x:auto;margin:16px 0}
.md-table{width:100%;border-collapse:collapse;font-size:14px;line-height:1.6}
.md-table th,.md-table td{border:1px solid #dfe2e5;padding:8px 12px;text-align:left;word-break:break-word}
.md-table th{background:#f0f4ff;font-weight:600;color:#3b4a6b}
.md-table tr:nth-child(even) td{background:#f8f9fc}
.md-table tr:hover td{background:#eef2ff}
.steps-log-viewer::-webkit-scrollbar{width:6px}
.steps-log-viewer::-webkit-scrollbar-track{background:transparent}
.steps-log-viewer::-webkit-scrollbar-thumb{background:#d0d7e5;border-radius:999px}
.steps-log-viewer::-webkit-scrollbar-thumb:hover{background:#b8c3d9}
.step{padding:10px 0;color:#475569;border-top:1px solid #f1f5f9;margin-top:0;font-size:12px;white-space:pre-wrap;word-break:break-word;overflow-wrap:anywhere}
.step:first-child{border-top:none;padding-top:4px}
.steps-stall-hint{margin:0 10px 12px;padding:9px 12px;background:#fffbeb;border:1px solid #fde68a;border-radius:8px;font-size:12px;color:#92400e;line-height:1.55;text-align:left}
.acts{display:flex;gap:2px;margin-top:8px;opacity:0;transition:opacity .15s}
.ai-row:hover .acts{opacity:1}
.memory-chips{display:flex;flex-wrap:wrap;gap:6px;margin-top:10px}
.memory-chip{display:inline-flex;align-items:center;gap:4px;padding:3px 10px;background:#f0f7ff;border:1px solid #bdd7f5;border-radius:20px;font-size:12px;color:#2b6cb0;line-height:1.4}
.memory-close{cursor:pointer;margin-left:4px;color:#90b4d4;font-size:13px;line-height:1}.memory-close:hover{color:#e53e3e}
.act{width:30px;height:30px;border-radius:8px;display:flex;align-items:center;justify-content:center;color:#9aa0a6;background:none;border:none;cursor:pointer;transition:background .12s}
.act:hover{background:#f0f4f9;color:#444746}
.dots{display:flex;gap:5px;padding-top:6px}
.dots span{width:8px;height:8px;border-radius:50%;background:#8c4fff;animation:bounce 1.2s infinite}
.dots span:nth-child(2){animation-delay:.2s}
.dots span:nth-child(3){animation-delay:.4s}
@keyframes bounce{0%,80%,100%{transform:translateY(0)}40%{transform:translateY(-8px)}}
</style> 
