import { request } from './client.js'
import { connectSSE } from './sse.js'

export const chatWithXinQing = (message, chatId) => {
  return connectSSE('/ai/xinqing/chat/sse', { message, chatId })
}

export const chatWithManus = (
  message,
  chatId,
  imageUrl,
  imageGenMode = 'auto',
  enhancedImage,
  pureText,
  smartDecision
) => {
  return connectSSE('/ai/manus/chat', {
    message,
    chatId,
    imageUrl,
    imageGenMode,
    enhancedImage,
    pureText,
    smartDecision
  })
}

export const listChatHistory = () => request.get('/chat/history/list')

export const getChatHistoryDetail = (sessionId) => {
  return request.get(`/chat/history/detail/${encodeURIComponent(sessionId)}`)
}

export const getOssPresignedUrl = (fileName) => {
  return request.get('/oss/presigned-url', { params: { fileName } })
}

export const uploadToOss = async (file) => {
  const res = await getOssPresignedUrl(file.name)
  const { uploadUrl, accessUrl } = res.data
  await fetch(uploadUrl, {
    method: 'PUT',
    headers: { 'Content-Type': file.type || 'image/jpeg' },
    body: file
  })
  const cleanUrl = accessUrl ? accessUrl.split('?')[0] : ''
  return cleanUrl
}

export const getPersona = () => request.get('/persona/profile')

export const updateBasicProfile = (profile) => request.put('/persona/basic', profile)

export const deleteMemory = (id) => {
  return request.delete(`/persona/memory/${encodeURIComponent(id)}`)
}

export const correctMemory = (newFact) => {
  return request.post('/persona/memory/correct', { newFact })
}
