<template>
  <ChatLayout
    title="心晴助手"
    placeholder="和心晴助手聊聊你现在的压力或情绪…"
    model-label="心晴 AI"
    :history-list="[]"
    :db-history-list="dbHistoryList"
    :active-session-id="chatId"
    @send="handleSend"
    @new-chat="newChat"
    @history-click="loadHistory"
  >
    <div class="chat-inner">
      <div v-if="messages.length===0" class="empty">
        <div class="e-logo"><Heart :size="36"/></div>
        <h2>你好，我是心晴助手</h2>
        <p>你可以和我聊工作压力、学习焦虑、人际冲突、失眠和低落情绪</p>
      </div>
      <div v-for="(msg,i) in messages" :key="i" class="msg-block">
        <div v-if="msg.isUser" class="user-row">
          <div class="user-bubble">{{ msg.content }}</div>
        </div>
        <div v-else class="ai-row">
          <div class="ai-ic"><Heart :size="13"/></div>
          <div class="ai-body">
            <div class="md" v-html="renderMd(msg.content)"></div>
            <div
              v-if="thinking && i === messages.length - 1 && !(msg.content || '').trim()"
              class="dots"
              aria-hidden="true"
            ><span></span><span></span><span></span></div>
            <div class="acts">
              <button class="act" @click="copy(msg.content)"><Copy :size="12"/></button>
              <button class="act"><ThumbsUp :size="12"/></button>
            </div>
          </div>
        </div>
      </div>
    </div>
  </ChatLayout>
</template>

<script setup>
import { ref, onMounted, onBeforeUnmount, nextTick } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { Heart, Copy, ThumbsUp } from 'lucide-vue-next'
import ChatLayout from '@/shared/components/chat/ChatLayout.vue'
import { chatWithXinQing, listChatHistory, getChatHistoryDetail } from '@/api'
import { renderMessageMarkdown } from '@/utils/markdownNormalizer'
import { useChatContentAutoScroll } from '@/composables/useChatContentAutoScroll'

const CARD_RE = /\[UI_DOWNLOAD_CARD:\s*([^\]]+)\]/g

const router = useRouter()
const route = useRoute()

const messages = ref([])
const thinking = ref(false)
const dbHistoryList = ref([])
const { scrollToBottom } = useChatContentAutoScroll()
let es = null

const initChatId = () => {
  const urlSession = route.query.session
  if (urlSession) return String(urlSession)
  const newId = 'xq_' + Math.random().toString(36).slice(2, 10)
  router.replace({ query: { ...route.query, session: newId } })
  return newId
}
const chatId = ref(initChatId())

const renderMd = (c) => renderMessageMarkdown(c || '', CARD_RE)
const copy = (t) => navigator.clipboard?.writeText(t.replace(/<[^>]*>/g, '').trim())

const fetchHistoryList = async () => {
  try {
    const res = await listChatHistory()
    dbHistoryList.value = (res.data || []).filter(item => String(item.sessionId || '').startsWith('xq_'))
  } catch (e) {
    console.warn('fetch xinqing history list failed', e)
  }
}

const loadHistory = async (h) => {
  if (!h?.sessionId || thinking.value) return
  if (es) es.close()
  chatId.value = h.sessionId
  router.push({ query: { ...route.query, session: h.sessionId } })
  try {
    const res = await getChatHistoryDetail(h.sessionId)
    const list = res.data || []
    messages.value = list.map(item => ({
      content: item.content || '',
      isUser: item.role === 'user',
      time: Date.now()
    }))
    await scrollToBottom(true)
  } catch (e) {
    console.warn('load xinqing history detail failed', e)
  }
}

const ensureWelcomeMessage = () => {
  if (messages.value.length > 0) return
  messages.value.push({
    content: '你好，我是心晴助手。你可以告诉我最近最困扰你的情绪或压力源，我会陪你梳理，并给你可立即执行的减压建议。',
    isUser: false,
    time: Date.now()
  })
}

const handleSend = async (text) => {
  if (!text || thinking.value) return
  messages.value.push({ content: text, isUser: true, time: Date.now() })
  if (es) es.close()
  thinking.value = true
  messages.value.push({ content: '', isUser: false, time: Date.now() })
  const idx = messages.value.length - 1
  await scrollToBottom(true)
  es = chatWithXinQing(text, chatId.value)
  es.onmessage = async (e) => {
    if (e.data === '[DONE]') {
      thinking.value = false
      es.close()
      await fetchHistoryList()
      await scrollToBottom(true)
      return
    }
    if (e.data) {
      messages.value[idx].content += e.data
      void scrollToBottom(false)
    }
  }
  es.onerror = async () => {
    thinking.value = false
    es.close()
    await fetchHistoryList()
  }
}

const newChat = () => {
  if (es) { es.close(); es = null }
  messages.value = []
  chatId.value = 'xq_' + Math.random().toString(36).slice(2, 10)
  router.push({ query: { ...route.query, session: chatId.value } })
  ensureWelcomeMessage()
}

onMounted(async () => {
  await fetchHistoryList()
  if (route.query.session) {
    const matched = dbHistoryList.value.find(item => item.sessionId === route.query.session)
    if (matched) {
      await loadHistory(matched)
      return
    }
  }
  ensureWelcomeMessage()
})

onBeforeUnmount(() => { if (es) es.close() })
</script>

<style scoped>
.chat-inner { max-width: 760px; margin: 0 auto; padding: 32px 24px 160px; }
.empty { display:flex; flex-direction:column; align-items:center; justify-content:center; min-height:calc(100vh - 200px); gap:16px; text-align:center; }
.e-logo { width:64px; height:64px; border-radius:50%; background:linear-gradient(135deg,#ff6b8b,#ff4562); display:flex; align-items:center; justify-content:center; color:white; }
.empty h2 { font-size:24px; font-weight:500; color:#1f1f1f; }
.empty p { font-size:14px; color:#5f6368; }
.msg-block { margin-bottom: 24px; }
.user-row { display:flex; justify-content:flex-end; }
.user-bubble { background:#f0f4f9; color:#1f1f1f; padding:12px 18px; border-radius:22px 22px 4px 22px; max-width:72%; font-size:15px; line-height:1.65; }
.ai-row { display:flex; gap:14px; align-items:flex-start; }
.ai-ic { width:28px; height:28px; border-radius:50%; background:linear-gradient(135deg,#ff6b8b,#ff4562); display:flex; align-items:center; justify-content:center; color:white; flex-shrink:0; margin-top:3px; }
.ai-body { flex:1; min-width:0; }
.md { font-size:15px; line-height:1.8; color:#1f1f1f; background:transparent; text-align:left; }
.md :deep(h1) { font-size:19px; font-weight:700; margin:14px 0 7px; color:#1f1f1f; }
.md :deep(h2) { font-size:17px; font-weight:600; margin:12px 0 6px; color:#1f1f1f; }
.md :deep(h3) { font-size:15px; font-weight:600; margin:10px 0 5px; color:#333; }
.md :deep(h4) { font-size:14px; font-weight:600; margin:8px 0 4px; color:#444; }
.md :deep(ul) { padding-left:22px; margin:7px 0; }
.md :deep(ol) { padding-left:22px; margin:7px 0; }
.md :deep(li) { margin:4px 0; line-height:1.7; }
.md :deep(p) { margin:5px 0; }
.md :deep(strong) { font-weight:600; }
.md :deep(em) { font-style:italic; color:#555; }
.md :deep(.cb) { background:#1e1e2e; border-radius:10px; padding:14px 18px; margin:12px 0; overflow-x:auto; }
.md :deep(.cb code) { font-family:Consolas,Monaco,monospace; font-size:13px; color:#cdd6f4; line-height:1.65; }
.md :deep(.ic) { background:#f0f4f9; padding:1px 6px; border-radius:4px; font-family:monospace; font-size:13px; color:#d63384; }
.md :deep(.md-link) { color:#ff4562; text-decoration:none; border-bottom:1px solid rgba(255,69,98,.3); }
.md :deep(.md-link:hover) { border-bottom-color:#ff4562; }
.md :deep(table) { width:100%; border-collapse:collapse; margin:10px 0; font-size:14px; }
.md :deep(th) { background:#f0f4f9; font-weight:600; padding:7px 10px; border:1px solid #dfe2e5; text-align:left; }
.md :deep(td) { padding:6px 10px; border:1px solid #dfe2e5; }
.acts { display:flex; gap:2px; margin-top:8px; opacity:0; transition:opacity .15s; }
.ai-row:hover .acts { opacity:1; }
.act { width:30px; height:30px; border-radius:8px; display:flex; align-items:center; justify-content:center; color:#9aa0a6; background:none; border:none; cursor:pointer; transition:background .12s; }
.act:hover { background:#fff0f2; color:#ff4562; }
.dots { display:flex; gap:5px; padding-top:6px; }
.dots span { width:8px; height:8px; border-radius:50%; background:#ff6b8b; animation:bounce 1.2s infinite; }
.dots span:nth-child(2) { animation-delay:.2s; }
.dots span:nth-child(3) { animation-delay:.4s; }
@keyframes bounce { 0%,80%,100%{transform:translateY(0)} 40%{transform:translateY(-8px)} }
</style>
