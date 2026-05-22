<template>
  <div class="root">
    <aside :class="['sidebar', {collapsed: !sidebarOpen}]">
      <div class="sb-top">
        <button class="icon-btn" @click="sidebarOpen=!sidebarOpen"><Menu :size="20"/></button>
        <transition name="sb">
          <button v-if="sidebarOpen" class="new-btn" @click="resetSession"><Plus :size="16"/><span>New chat</span></button>
        </transition>
      </div>
      <transition name="sb">
        <div v-if="sidebarOpen" class="sb-body">
          <div class="sb-label">功能</div>
          <div :class="['sb-item',{active:route.path==='/super-agent'}]" @click="router.push('/super-agent')"><Bot :size="16"/><span>AI 超级智能体</span></div>
          <div :class="['sb-item',{active:route.path==='/xinqing'}]" @click="router.push('/xinqing')"><Heart :size="16"/><span>心晴助手</span></div>
          <div class="sb-item" @click="memoryDrawerVisible=true"><Library :size="16"/><span>我的 AI 记忆</span></div>
          <div :class="['sb-item',{active:route.path==='/'}]" @click="router.push('/')"><HomeIcon :size="16"/><span>返回首页</span></div>

          <div v-if="dbHistoryList.length">
            <div class="sb-label" style="margin-top:14px">历史对话</div>
            <div
              v-for="(h, i) in dbHistoryList"
              :key="h.sessionId"
              :class="['sb-item sb-hist', {active: h.sessionId === activeSessionId}]"
              @click="onHistoryClick(h)"
            >
              <MessageSquare :size="13"/>
              <span class="hist-title">{{ h.title || '新对话' }}</span>
            </div>
          </div>

          <div v-else-if="historyList.length">
            <div class="sb-label" style="margin-top:14px">最近对话</div>
            <div v-for="(h, i) in historyList" :key="i" :class="['sb-item sb-hist', {active: i===activeHist}]" @click="activeHist=i">
              <MessageSquare :size="13"/><span>{{ h }}</span>
            </div>
          </div>
        </div>
      </transition>
      <div class="sb-bottom">
        <button class="sb-bottom-btn"><Settings :size="18"/><transition name="sb"><span v-if="sidebarOpen">Settings &amp; help</span></transition></button>
      </div>
    </aside>
    <main class="main">
      <header class="topbar">
        <div class="topbar-left">
          <component :is="titleIcon" :size="16" class="title-icon"/>
          <span class="title-text">{{ title }}</span>
          <span v-if="isGenerating" class="thinking"><Zap :size="11"/> 思考中…</span>
        </div>
        <div class="topbar-right">
          <button class="icon-btn"><Share2 :size="17"/></button>
          <button class="avatar-btn"><User :size="15"/></button>
        </div>
      </header>
      <div class="content-area" ref="contentAreaRef">
        <slot />
      </div>
      <div class="input-dock">
        <!-- 图片预览缩略图（上传后显示） -->
        <div v-if="pendingImagePreview" class="img-preview-bar">
          <div class="img-preview-wrap">
            <img :src="pendingImagePreview" class="img-thumb" alt="待发送图片"/>
            <span v-if="imageUploading" class="img-uploading">上传中...</span>
            <button class="img-remove" @click="clearPendingImage"><XIcon :size="12"/></button>
          </div>
        </div>
        <div class="capsule">
          <!-- 隐藏的 file input -->
          <input ref="fileInputRef" type="file" accept="image/*" style="display:none" @change="onFileSelected"/>
          <button class="cap-btn" @click="triggerFileSelect" :title="'上传图片'"><Paperclip :size="17"/></button>
          <textarea ref="taRef" v-model="inputVal" :placeholder="placeholder" @keydown.enter.exact.prevent="doSend" @input="autoResize" rows="1"/>
          <div class="cap-right">
            <button class="model-tag">{{ modelLabel }} <ChevronDown :size="11"/></button>
            <div class="image-mode-dropdown">
              <button class="image-mode-trigger" @click="imageModeMenuOpen = !imageModeMenuOpen" :title="'图片模式：' + imageModeLabel">
                <span>{{ imageModeLabel }}</span>
                <ChevronDown :size="12"/>
              </button>
              <div v-if="imageModeMenuOpen" class="image-mode-menu">
                <button :class="['image-mode-item', { active: imageGenMode === 'on' }]" @click="setImageMode('on')">增强出图</button>
                <button :class="['image-mode-item', { active: imageGenMode === 'off' }]" @click="setImageMode('off')">纯文本回复</button>
                <button :class="['image-mode-item', { active: imageGenMode === 'auto' }]" @click="setImageMode('auto')">智能决策</button>
              </div>
            </div>
            <button class="cap-btn"><Mic :size="17"/></button>
            <button :class="['send-btn',{active:inputVal.trim() && !imageUploading}]" @click="doSend" :disabled="!inputVal.trim()||isGenerating||imageUploading"><ArrowUp :size="15"/></button>
          </div>
        </div>
        <p class="disc">AI can make mistakes. Please check important info.</p>
      </div>
    </main>

    <!-- AI 记忆抽屉 -->
    <MemoryDrawer :visible="memoryDrawerVisible" @close="memoryDrawerVisible=false" />
  </div>
</template>

<script setup>
import { ref, nextTick, computed } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { Menu, Plus, Bot, Heart, Home as HomeIcon, Settings, Sparkles, User, Zap, Share2, Paperclip, Mic, ArrowUp, ChevronDown, MessageSquare, Library, X as XIcon } from 'lucide-vue-next'
import MemoryDrawer from '@/shared/components/memory/MemoryDrawer.vue'
import { uploadToOss } from '@/api'

// ===== Props & Emits =====
const props = defineProps({
  title: { type: String, default: 'AI 智能助手' },
  titleIcon: { default: () => Sparkles },
  placeholder: { type: String, default: 'Ask Gemini AI…' },
  modelLabel: { type: String, default: 'AI' },
  // 兼容旧版本：本地内存历史列表（字符串数组）
  historyList: { type: Array, default: () => [] },
  // 新版：来自数据库的历史会话列表 [{sessionId, title, updateTime}]
  dbHistoryList: { type: Array, default: () => [] },
  // 当前激活的 sessionId，用于高亮侧边栏
  activeSessionId: { type: String, default: '' },
  scrollRef: { default: null },
})
const emit = defineEmits(['send', 'new-chat', 'history-click'])

// ===== 路由 =====
const router = useRouter()
const route = useRoute()

// ===== 侧边栏状态 =====
const sidebarOpen = ref(true)
const activeHist = ref(-1)
const memoryDrawerVisible = ref(false)

// ===== 输入框状态 =====
const inputVal = ref('')
const isGenerating = ref(false)
const imageGenMode = ref('auto') // auto | on | off
const imageModeMenuOpen = ref(false)
const imageModeLabelMap = { on: '增强出图', off: '纯文本回复', auto: '智能决策' }
const imageModeLabel = computed(() => imageModeLabelMap[imageGenMode.value] || imageModeLabelMap.auto)
const setImageMode = (mode) => { imageGenMode.value = mode; imageModeMenuOpen.value = false }
const taRef = ref(null)
const contentAreaRef = ref(null)

// ===== 图片上传状态 =====
const fileInputRef = ref(null)
const pendingImageFile = ref(null)   // 待上传的 File 对象
const pendingImagePreview = ref('')  // 本地预览 blob URL
const pendingImageUrl = ref('')      // OSS 访问 URL（上传完成后）
const imageUploading = ref(false)

const triggerFileSelect = () => fileInputRef.value?.click()

const onFileSelected = async (e) => {
  const file = e.target.files?.[0]
  if (!file) return
  // 本地预览
  pendingImageFile.value = file
  pendingImagePreview.value = URL.createObjectURL(file)
  pendingImageUrl.value = ''
  // 立即上传到 OSS
  imageUploading.value = true
  try {
    pendingImageUrl.value = await uploadToOss(file)
  } catch (err) {
    console.error('[OSS] upload failed', err)
    alert('图片上传失败，请重试')
    clearPendingImage()
  } finally {
    imageUploading.value = false
    // 重置 input，允许重复选同一文件
    e.target.value = ''
  }
}

const clearPendingImage = () => {
  if (pendingImagePreview.value) URL.revokeObjectURL(pendingImagePreview.value)
  pendingImageFile.value = null
  pendingImagePreview.value = ''
  pendingImageUrl.value = ''
}

// ===== 工具函数 =====

const autoResize = () => {
  const el = taRef.value; if (!el) return
  el.style.height = 'auto'
  el.style.height = Math.min(el.scrollHeight, 160) + 'px'
}

const isNearBottom = () => {
  const container = props.scrollRef || contentAreaRef.value
  if (!container) return true
  return container.scrollHeight - container.scrollTop - container.clientHeight < 100
}

const scrollToBottom = async (force = false) => {
  await nextTick()
  const container = props.scrollRef || contentAreaRef.value
  if (!container) return
  if (!force && !isNearBottom()) return
  container.scrollTop = container.scrollHeight
}

const doSend = () => {
  const text = inputVal.value.trim()
  if (!text || isGenerating.value) return
  // 安全校验：必须是 OSS 网络 URL，不能是 blob 或带签名参数的链接
  let imageUrl = pendingImageUrl.value || ''
  if (imageUrl.startsWith('blob:')) {
    console.error('[doSend] 图片尚未上传完成，不能发送 blob 链接')
    return
  }
  // 截断签名参数，只保留干净的绝对路径
  if (imageUrl.includes('?')) {
    imageUrl = imageUrl.split('?')[0]
  }
  emit('send', text, imageUrl, imageGenMode.value)
  inputVal.value = ''
  clearPendingImage()
  if (taRef.value) taRef.value.style.height = 'auto'
}

const resetSession = () => {
  activeHist.value = -1
  emit('new-chat')
  scrollToBottom(true)
}

/** 点击历史会话 */
const onHistoryClick = (h) => {
  emit('history-click', h)
}

defineExpose({ isGenerating, scrollToBottom, resetSession })
</script>

<style scoped>
.root{display:flex;width:100vw;height:100vh;overflow:hidden;background:#fff}
.sidebar{width:280px;min-width:280px;height:100%;background:#f0f4f9;display:flex;flex-direction:column;flex-shrink:0;transition:width .28s cubic-bezier(.4,0,.2,1),min-width .28s;overflow:hidden}
.sidebar.collapsed{width:60px;min-width:60px}
.sb-top{display:flex;align-items:center;gap:6px;padding:10px 12px 8px}
.new-btn{display:flex;align-items:center;gap:8px;padding:8px 18px 8px 12px;border-radius:24px;font-size:14px;font-weight:500;color:#1f1f1f;background:none;border:none;cursor:pointer;white-space:nowrap;transition:background .15s}
.new-btn:hover{background:rgba(0,0,0,.07)}
.sb-body{flex:1;overflow-y:auto;padding:0 8px}
.sb-label{font-size:11px;font-weight:600;color:#80868b;padding:6px 8px 3px;letter-spacing:.5px;text-transform:uppercase}
.sb-item{display:flex;align-items:center;gap:10px;padding:9px 10px;border-radius:10px;font-size:13.5px;color:#3c4043;cursor:pointer;transition:background .12s;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.sb-item:hover{background:rgba(0,0,0,.07)}
.sb-item.active{background:#e8f0fe;color:#1a73e8;font-weight:500}
.sb-hist{color:#5f6368;font-size:13px}
.hist-title{overflow:hidden;text-overflow:ellipsis;white-space:nowrap;max-width:180px}
.sb-bottom{padding:10px 8px;border-top:1px solid rgba(0,0,0,.06)}
.sb-bottom-btn{display:flex;align-items:center;gap:10px;width:100%;padding:9px 10px;border-radius:10px;font-size:13.5px;color:#3c4043;background:none;border:none;cursor:pointer;transition:background .12s;white-space:nowrap}
.sb-bottom-btn:hover{background:rgba(0,0,0,.07)}
.main{flex:1;min-height:0;height:100%;background:#fff;display:flex;flex-direction:column;position:relative;overflow:hidden}
.topbar{display:flex;align-items:center;justify-content:space-between;padding:0 24px;height:56px;border-bottom:1px solid rgba(0,0,0,.06);flex-shrink:0;background:rgba(255,255,255,.95);backdrop-filter:blur(8px);position:relative;z-index:10}
.topbar-left{display:flex;align-items:center;gap:8px}
.title-icon{color:#8c4fff}
.title-text{font-size:15px;font-weight:500;color:#1f1f1f}
.thinking{display:inline-flex;align-items:center;gap:4px;font-size:12px;color:#8c4fff;background:#f3ebff;padding:3px 9px;border-radius:12px}
.topbar-right{display:flex;align-items:center;gap:4px}
.avatar-btn{width:34px;height:34px;border-radius:50%;background:#e8eaed;display:flex;align-items:center;justify-content:center;color:#444746;border:none;cursor:pointer}
.avatar-btn:hover{background:#dadce0}
.icon-btn{width:38px;height:38px;border-radius:50%;display:flex;align-items:center;justify-content:center;color:#444746;background:none;border:none;cursor:pointer;transition:background .15s;flex-shrink:0}
.icon-btn:hover{background:rgba(0,0,0,.07)}
.content-area{flex:1;min-height:0;overflow-y:auto}
.input-dock{position:absolute;bottom:0;left:0;right:0;padding:16px 24px 20px;background:linear-gradient(to top,#fff 65%,transparent);display:flex;flex-direction:column;align-items:center;z-index:20}
.capsule{width:100%;max-width:760px;background:#f0f4f9;border-radius:28px;padding:10px 12px 10px 16px;display:flex;align-items:center;gap:8px;box-shadow:0 2px 12px rgba(0,0,0,.07)}
.capsule textarea{flex:1;border:none;background:transparent;resize:none;outline:none;font-size:15px;line-height:1.6;max-height:160px;font-family:inherit;color:#1f1f1f;padding:0;margin:0;display:block;}
.capsule textarea::placeholder{color:#9aa0a6}
.cap-right{display:flex;align-items:center;gap:4px;flex-shrink:0}
.cap-btn{width:36px;height:36px;border-radius:50%;display:flex;align-items:center;justify-content:center;color:#5f6368;background:none;border:none;cursor:pointer;transition:background .15s, color .15s, box-shadow .15s}
.cap-btn:hover{background:rgba(0,0,0,.07)}
.image-mode-dropdown{position:relative}
.image-mode-trigger{height:30px;padding:0 10px;border-radius:16px;display:flex;align-items:center;gap:6px;font-size:12px;font-weight:500;color:#3c4043;background:#e8eaed;border:1px solid #cfd4da;white-space:nowrap;transition:all .15s}
.image-mode-trigger:hover{background:#dde1e6;border-color:#bcc3cb;color:#202124}
.image-mode-menu{position:absolute;right:0;bottom:36px;min-width:132px;padding:6px;background:#fff;border:1px solid #e0e3e7;border-radius:10px;box-shadow:0 8px 20px rgba(60,64,67,.16);z-index:40}
.image-mode-item{width:100%;height:30px;padding:0 10px;border-radius:8px;text-align:left;font-size:12px;font-weight:500;color:#3c4043;background:transparent;border:none;transition:all .12s}
.image-mode-item:hover{background:#eceff1;color:#202124}
.image-mode-item.active{background:#dadce0;color:#202124}
.model-tag{display:flex;align-items:center;gap:3px;padding:4px 10px;border-radius:16px;font-size:12px;font-weight:500;color:#5f6368;background:rgba(0,0,0,.06);border:none;cursor:pointer;white-space:nowrap}
.model-tag:hover{background:rgba(0,0,0,.1)}
.send-btn{width:36px;height:36px;border-radius:50%;background:#e3e3e3;display:flex;align-items:center;justify-content:center;color:#999;border:none;cursor:pointer;transition:background .2s,color .2s;flex-shrink:0}
.send-btn.active{background:#0d47a1;color:#fff}
.send-btn:disabled{opacity:.5;cursor:not-allowed}
.disc{text-align:center;font-size:11px;color:#bdc1c6;margin-top:8px;max-width:760px}
.img-preview-bar{width:100%;max-width:760px;margin-bottom:8px;padding:0 4px}
.img-preview-wrap{position:relative;display:inline-block}
.img-thumb{width:72px;height:72px;object-fit:cover;border-radius:10px;border:2px solid #e8f0fe;display:block}
.img-uploading{position:absolute;inset:0;background:rgba(0,0,0,.45);border-radius:10px;display:flex;align-items:center;justify-content:center;font-size:11px;color:#fff}
.img-remove{position:absolute;top:-6px;right:-6px;width:18px;height:18px;border-radius:50%;background:#e53935;color:#fff;border:none;cursor:pointer;display:flex;align-items:center;justify-content:center;padding:0}
.sb-enter-active,.sb-leave-active{transition:opacity .2s,transform .2s}
.sb-enter-from,.sb-leave-to{opacity:0;transform:translateX(-8px)}
@media(max-width:768px){.sidebar{display:none}}
</style>
