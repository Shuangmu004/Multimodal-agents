import { ref, onMounted, onBeforeUnmount, nextTick } from 'vue'

/** 主对话区在「可滚动」范围内判断为跟底的像素裕量（过大会导致用户稍离开底部仍被不断拽回） */
const BOTTOM_FOLLOW_PX = 64

/**
 * 主滚动容器为 ChatLayout 的 .content-area。
 * 仅当 followBottom 为 true 时自动把内容区滚到最下；用户向上滚轮/上划阅读后，不再强跟，避免「滚轮被卡在底部」。
 */
export function useChatContentAutoScroll() {
  const followBottom = ref(true)
  const container = ref(null)

  const getEl = () => container.value || document.querySelector('.content-area')

  const distFromBottom = (el) => el.scrollHeight - el.scrollTop - el.clientHeight

  const onScroll = () => {
    const el = getEl()
    if (!el) return
    const d = distFromBottom(el)
    if (d < 24) followBottom.value = true
    if (d > BOTTOM_FOLLOW_PX) followBottom.value = false
  }

  const onWheel = (e) => {
    if (e.deltaY < 0) followBottom.value = false
  }

  const bind = () => {
    const el = getEl()
    if (!el) return
    if (container.value === el) return
    if (container.value) unbind()
    container.value = el
    el.addEventListener('scroll', onScroll, { passive: true })
    el.addEventListener('wheel', onWheel, { passive: true })
  }

  const unbind = () => {
    const el = container.value
    if (!el) return
    el.removeEventListener('scroll', onScroll)
    el.removeEventListener('wheel', onWheel)
    container.value = null
  }

  /**
   * @param {boolean} force 用户发送/切会话等场景：强制定位且恢复「跟底」
   */
  const scrollToBottom = async (force = false) => {
    await nextTick()
    const el = getEl()
    if (!el) return
    if (force) {
      followBottom.value = true
      el.scrollTop = el.scrollHeight
      return
    }
    if (!followBottom.value) return
    if (distFromBottom(el) > BOTTOM_FOLLOW_PX) return
    el.scrollTop = el.scrollHeight
  }

  onMounted(() => {
    void nextTick().then(() => {
      bind()
      if (!container.value) {
        setTimeout(() => bind(), 80)
      }
    })
  })

  onBeforeUnmount(() => {
    unbind()
  })

  return { followBottom, scrollToBottom }
}
