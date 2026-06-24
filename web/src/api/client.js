import axios from 'axios'

const envBaseUrl = import.meta.env.VITE_API_BASE_URL
export const API_BASE_URL = envBaseUrl
  || (import.meta.env.DEV ? 'http://localhost:8124/api' : '/api')

const initUserId = () => {
  let uid = localStorage.getItem('mockUserId')
  if (!uid) {
    uid = 'lin_' + Math.random().toString(36).slice(2, 10)
    localStorage.setItem('mockUserId', uid)
  }
  return uid
}

export const getCurrentUserId = () => localStorage.getItem('mockUserId') || initUserId()

initUserId()

export const request = axios.create({
  baseURL: API_BASE_URL,
  timeout: 60000
})

request.interceptors.request.use(config => {
  config.headers['X-User-Id'] = getCurrentUserId()
  return config
})

request.interceptors.response.use(
  response => {
    // 统一返回封装 ApiResponse<T> = { code, message, data }：自动解包，使业务代码继续读取 res.data
    const body = response.data
    if (body && typeof body === 'object' && 'code' in body && 'data' in body) {
      if (body.code !== 0) {
        return Promise.reject(new Error(body.message || `业务错误（code ${body.code}）`))
      }
      response.data = body.data
    }
    return response
  },
  error => {
    if (error.response) {
      const { status, data } = error.response
      const serverMsg = data?.message || data?.error || data?.msg || ''
      const readable = serverMsg || `请求失败（HTTP ${status}）`
      return Promise.reject(new Error(readable))
    }
    if (error.request) {
      return Promise.reject(new Error('网络异常：未收到服务响应，请检查后端服务或网络连接'))
    }
    return Promise.reject(new Error(error.message || '请求配置错误'))
  }
)
