import Cookies from 'js-cookie'
import { isPathMatch } from './validate.js'

// 使用项目专属 Cookie 键名，避免与同主机其他项目默认 Admin-Token 互相覆盖或串号
export const TokenKey = 'SmartRent-Token'

export const AUTH_EXPIRED_MESSAGE = '无效的会话，或者会话已过期，请重新登录。'

// 允许游客直接访问的公开白名单路由（残留过期 Token 时静默清理，不弹错误红框）
export const PUBLIC_WHITE_LIST = ['/login', '/register', '/portal', '/portal/**']

export function isWhiteListPath(path = '') {
  const normalized = String(path || '').split('?')[0] || '/'
  return PUBLIC_WHITE_LIST.some(pattern => isPathMatch(pattern, normalized))
}

/**
 * 校验并规范化登录回跳路径：仅允许站内单斜杠相对路径，拒绝 //evil.com 或外链协议
 */
export function sanitizeRedirectPath(raw, fallback = '/') {
  if (typeof raw !== 'string') return fallback
  const trimmed = raw.trim()
  if (!trimmed || !trimmed.startsWith('/') || trimmed.startsWith('//') || trimmed.includes('\\')) {
    return fallback
  }
  return trimmed
}

export function createAuthExpiredError() {
  const err = new Error(AUTH_EXPIRED_MESSAGE)
  err.code = 401
  err.isAuthExpired = true
  return err
}

export function isAuthExpiredError(err) {
  if (!err) return false
  if (typeof err === 'string') {
    return err === AUTH_EXPIRED_MESSAGE
  }
  return Boolean(err.isAuthExpired || err.code === 401 || err.message === AUTH_EXPIRED_MESSAGE)
}

function readHeaderValue(headers, key) {
  if (!headers || typeof headers !== 'object') return undefined
  if (typeof headers.get === 'function') {
    return headers.get(key)
  }
  if (key in headers) {
    return headers[key]
  }
  const lowerKey = key.toLowerCase()
  for (const name of Object.keys(headers)) {
    if (name.toLowerCase() === lowerKey) {
      return headers[name]
    }
  }
  return undefined
}

/**
 * 判断请求是否开启静默鉴权：
 * 1. 优先读取 Axios 顶层 config.silentAuth；
 * 2. 兼容历史 headers.silentAuth 传入（含 AxiosHeaders 归一化后的字符串 'true'）。
 */
export function isSilentAuthRequest(config) {
  if (!config || typeof config !== 'object') return false
  if (typeof config.silentAuth === 'boolean') {
    return config.silentAuth
  }
  if (config.silentAuth === 'true') {
    return true
  }
  const headerSilent = readHeaderValue(config.headers, 'silentAuth')
  return headerSilent === true || headerSilent === 'true'
}

/**
 * 规范化静默鉴权配置并剥离 headers.silentAuth，
 * 避免 Axios 将其作为自定义 HTTP 请求头发出而触发额外的 CORS 预检。
 */
export function normalizeSilentAuthConfig(config) {
  if (!config || typeof config !== 'object') return config
  if (isSilentAuthRequest(config)) {
    config.silentAuth = true
  }
  if (config.headers && typeof config.headers === 'object') {
    if (typeof config.headers.delete === 'function') {
      config.headers.delete('silentAuth')
    } else {
      for (const name of Object.keys(config.headers)) {
        if (name.toLowerCase() === 'silentauth') {
          delete config.headers[name]
        }
      }
    }
  }
  return config
}

/**
 * 构造统一的 401 未认证处理器：
 * 1. 先立即清除本地失效会话，防止并发请求或刷新继续携带旧 Token；
 * 2. 公开白名单页、首页或显式 silentAuth 请求静默放行，不弹登录过期确认框；
 * 3. 管理后台等受保护页在并发 401 时通过 isRelogin.show 互斥标记仅弹一次确认框；
 * 4. 通过 Promise.resolve().then(...) 包裹 confirmRelogin() 防止同步抛错导致锁永久卡死；
 * 5. 用户确认整页跳转前保持锁不释放，避免页面卸载前并发 401 二次闪烁弹窗（仅在取消或跳转异常时释放）。
 */
export function createUnauthorizedHandler({
  isRelogin,
  clearSession,
  confirmRelogin,
  onRedirect,
  getCurrentPath
}) {
  return function handleUnauthorized(config = {}) {
    const currentPath = typeof getCurrentPath === 'function' ? (getCurrentPath() || '') : ''
    const isSilent = Boolean(
      isSilentAuthRequest(config) ||
      isWhiteListPath(currentPath) ||
      currentPath === '/'
    )

    // 立即清除失效的 Cookie 与本地登录态，避免刷新或并发请求继续携带旧 Token
    clearSession()

    if (isSilent || isRelogin.show) {
      return Promise.reject(createAuthExpiredError())
    }

    isRelogin.show = true
    Promise.resolve()
      .then(() => confirmRelogin())
      .then(() => {
        if (typeof onRedirect === 'function') {
          try {
            // 整页跳转前保持 isRelogin.show = true，避免页面卸载前并发 401 再次闪烁弹窗
            onRedirect('/login')
          } catch {
            isRelogin.show = false
          }
        } else {
          isRelogin.show = false
        }
      })
      .catch(() => {
        isRelogin.show = false
      })
    return Promise.reject(createAuthExpiredError())
  }
}

export function getToken() {
  const token = Cookies.get(TokenKey)
  if (!token || token === 'undefined' || token === 'null') {
    return ''
  }
  return token
}

export function setToken(token) {
  return Cookies.set(TokenKey, token, { path: '/', sameSite: 'Lax' })
}

export function removeToken() {
  return Cookies.remove(TokenKey, { path: '/' })
}
