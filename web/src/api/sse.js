import { API_BASE_URL, getCurrentUserId } from './client.js'

/**
 * SSE（EventSource）连接。因浏览器限制，userId 通过 query 传递。
 */
export const connectSSE = (url, params, onMessage, onError) => {
  const allParams = { ...params, userId: getCurrentUserId() }
  const queryString = Object.keys(allParams)
    .filter(key => allParams[key] !== undefined && allParams[key] !== null && allParams[key] !== '')
    .map(key => `${encodeURIComponent(key)}=${encodeURIComponent(allParams[key])}`)
    .join('&')
  const fullUrl = `${API_BASE_URL}${url}?${queryString}`

  console.debug('[SSE] connecting:', fullUrl)
  const eventSource = new EventSource(fullUrl)
  eventSource.__closeReason = 'unknown'

  const rawClose = eventSource.close.bind(eventSource)
  eventSource.close = () => {
    if (eventSource.__closeReason === 'unknown') {
      eventSource.__closeReason = 'manual'
    }
    rawClose()
  }

  eventSource.onmessage = event => {
    if (onMessage) onMessage(event.data)
  }

  // 后端约定的统一错误事件：event: error, data: {"code":..,"message":..}
  eventSource.addEventListener('error', event => {
    if (!event || event.data === undefined) return
    let message = '服务异常，请稍后再试'
    try {
      const parsed = JSON.parse(event.data)
      message = parsed.message || message
    } catch (_) {
      message = event.data || message
    }
    if (onError) onError({ type: 'sse_business_error', message, url: fullUrl })
    eventSource.__closeReason = 'business_error'
    eventSource.close()
  })

  eventSource.onerror = error => {
    const payload = {
      type: 'sse_error',
      message: 'SSE 连接异常或中断',
      url: fullUrl,
      readyState: eventSource.readyState,
      closeReason: eventSource.__closeReason === 'unknown' ? 'error' : eventSource.__closeReason,
      raw: error
    }
    if (onError) onError(payload)
    eventSource.__closeReason = 'error'
    eventSource.close()
  }

  return eventSource
}
