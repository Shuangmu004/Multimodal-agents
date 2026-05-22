/**
 * API 聚合导出：http 客户端、SSE、业务接口。
 * 可按需 import { request } from '@/api/client' 等子模块。
 */
export { API_BASE_URL, getCurrentUserId, request } from './client.js'
export { connectSSE } from './sse.js'
export {
  chatWithXinQing,
  chatWithManus,
  listChatHistory,
  getChatHistoryDetail,
  getOssPresignedUrl,
  uploadToOss,
  getPersona,
  updateBasicProfile,
  deleteMemory,
  correctMemory
} from './endpoints.js'

import { getCurrentUserId } from './client.js'
import {
  chatWithXinQing,
  chatWithManus,
  listChatHistory,
  getChatHistoryDetail,
  getPersona,
  updateBasicProfile,
  deleteMemory,
  correctMemory
} from './endpoints.js'

export default {
  chatWithXinQing,
  chatWithManus,
  listChatHistory,
  getChatHistoryDetail,
  getPersona,
  updateBasicProfile,
  deleteMemory,
  correctMemory,
  getCurrentUserId
}
