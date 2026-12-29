import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import axios, { AxiosHeaders } from 'axios'

// 轻量浏览器 Cookie 模拟环境（js-cookie 依赖 document.cookie）
function createMockDocument() {
  const jar = new Map()
  return {
    get cookie() {
      return Array.from(jar.entries())
        .map(([k, v]) => `${k}=${v}`)
        .join('; ')
    },
    set cookie(raw) {
      const parts = String(raw).split(';').map(s => s.trim())
      const [pair, ...attrs] = parts
      const eqIdx = pair.indexOf('=')
      if (eqIdx === -1) return
      const key = pair.slice(0, eqIdx)
      const val = pair.slice(eqIdx + 1)
      const isExpired = attrs.some(a =>
        /^expires=thu,\s*01\s*jan\s*1970/i.test(a) || /^max-age=0$/i.test(a)
      )
      if (isExpired) {
        jar.delete(key)
      } else {
        jar.set(key, val)
      }
    },
    _clear() {
      jar.clear()
    }
  }
}

const mockDocument = createMockDocument()
globalThis.document = mockDocument

const {
  TokenKey,
  AUTH_EXPIRED_MESSAGE,
  PUBLIC_WHITE_LIST,
  isWhiteListPath,
  sanitizeRedirectPath,
  createAuthExpiredError,
  isAuthExpiredError,
  isSilentAuthRequest,
  normalizeSilentAuthConfig,
  createUnauthorizedHandler,
  getToken,
  setToken,
  removeToken
} = await import('../src/utils/auth.js')

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const srcDir = path.resolve(__dirname, '../src')

test('TokenKey 使用专属 SmartRent-Token，不与 Admin-Token 冲突，且过滤脏值', () => {
  mockDocument._clear()
  assert.equal(TokenKey, 'SmartRent-Token')

  // 同主机残留其他项目的 Admin-Token 时，SmartRent 不得误读
  mockDocument.cookie = 'Admin-Token=foreign-token-123'
  assert.equal(getToken(), '')

  // 写入与读取 SmartRent-Token
  setToken('valid-smartrent-jwt')
  assert.equal(getToken(), 'valid-smartrent-jwt')
  assert.ok(mockDocument.cookie.includes('SmartRent-Token=valid-smartrent-jwt'))

  // 脏字符串 undefined / null 视为无 Token
  setToken('undefined')
  assert.equal(getToken(), '')
  setToken('null')
  assert.equal(getToken(), '')

  // 清除 SmartRent-Token 不影响其他 Cookie
  setToken('to-be-removed')
  removeToken()
  assert.equal(getToken(), '')
  assert.ok(mockDocument.cookie.includes('Admin-Token=foreign-token-123'))
})

test('公开白名单路径、站内重定向安全校验与 401 错误判定准确', () => {
  assert.deepEqual(PUBLIC_WHITE_LIST, ['/login', '/register', '/portal', '/portal/**'])
  assert.equal(isWhiteListPath('/login'), true)
  assert.equal(isWhiteListPath('/register?from=portal'), true)
  assert.equal(isWhiteListPath('/portal'), true)
  assert.equal(isWhiteListPath('/portal/house/12'), true)
  assert.equal(isWhiteListPath('/portal/my?tab=bills'), true)

  assert.equal(isWhiteListPath('/index'), false)
  assert.equal(isWhiteListPath('/rental/house'), false)
  assert.equal(isWhiteListPath('/system/user'), false)

  // 防开放重定向校验
  assert.equal(sanitizeRedirectPath('/portal/my?tab=bills'), '/portal/my?tab=bills')
  assert.equal(sanitizeRedirectPath('//evil.example.com/phish'), '/')
  assert.equal(sanitizeRedirectPath('https://evil.example.com'), '/')
  assert.equal(sanitizeRedirectPath('/\\evil.example.com'), '/')
  assert.equal(sanitizeRedirectPath(''), '/')

  const expiredErr = createAuthExpiredError()
  assert.equal(expiredErr.code, 401)
  assert.equal(expiredErr.isAuthExpired, true)
  assert.equal(expiredErr.message, AUTH_EXPIRED_MESSAGE)

  assert.equal(isAuthExpiredError(expiredErr), true)
  assert.equal(isAuthExpiredError(AUTH_EXPIRED_MESSAGE), true)
  assert.equal(isAuthExpiredError({ code: 401 }), true)
  assert.equal(isAuthExpiredError(new Error('network error')), false)
  assert.equal(isAuthExpiredError(null), false)
})

test('公开页、首页与 silentAuth 收到 401 时立即清理会话且保持静默不弹窗', async () => {
  for (const scenario of [
    { path: '/portal', config: {} },
    { path: '/portal/house/8', config: {} },
    { path: '/login', config: {} },
    { path: '/', config: {} },
    { path: '/rental/house', config: { silentAuth: true } },
    { path: '/rental/house', config: { headers: { silentAuth: true } } },
    { path: '/rental/house', config: { headers: { silentAuth: 'true' } } }
  ]) {
    mockDocument._clear()
    setToken('stale-token')
    const isRelogin = { show: false }
    let clearedCount = 0
    let confirmCount = 0
    let redirectTarget = ''

    const handleUnauthorized = createUnauthorizedHandler({
      isRelogin,
      clearSession: () => {
        clearedCount += 1
        removeToken()
      },
      getCurrentPath: () => scenario.path,
      confirmRelogin: () => {
        confirmCount += 1
        return Promise.resolve()
      },
      onRedirect: (target) => {
        redirectTarget = target
      }
    })

    await assert.rejects(() => handleUnauthorized(scenario.config), (err) => {
      assert.equal(isAuthExpiredError(err), true)
      return true
    })

    assert.equal(clearedCount, 1, `路径 ${scenario.path} 应立即清理本地会话`)
    assert.equal(getToken(), '', `路径 ${scenario.path} 应清除 SmartRent-Token Cookie`)
    assert.equal(confirmCount, 0, `路径 ${scenario.path} 应静默处理，不得弹窗`)
    assert.equal(isRelogin.show, false)
    assert.equal(redirectTarget, '')
  }
})

test('后台受保护页并发 401 仅弹一次确认框，取消释放锁，确认整页跳转前保持锁不二次闪烁', async () => {
  mockDocument._clear()
  setToken('expired-admin-token')
  const isRelogin = { show: false }
  let clearedCount = 0
  let confirmCount = 0
  let redirectTarget = ''
  let resolveDialog
  let rejectDialog

  const handleUnauthorized = createUnauthorizedHandler({
    isRelogin,
    clearSession: () => {
      clearedCount += 1
      removeToken()
    },
    getCurrentPath: () => '/rental/house',
    confirmRelogin: () => {
      confirmCount += 1
      return new Promise((resolve, reject) => {
        resolveDialog = resolve
        rejectDialog = reject
      })
    },
    onRedirect: (target) => {
      redirectTarget = target
    }
  })

  // 模拟后台页面同时发出 3 个接口均返回 401
  const results = await Promise.allSettled([
    handleUnauthorized({}),
    handleUnauthorized({}),
    handleUnauthorized({})
  ])

  assert.equal(results.every(r => r.status === 'rejected' && isAuthExpiredError(r.reason)), true)
  assert.equal(clearedCount, 3)
  assert.equal(getToken(), '')
  assert.equal(confirmCount, 1, '并发 401 仅允许弹出一次重新登录确认框')
  assert.equal(isRelogin.show, true)

  // 等待微任务让 Promise.resolve().then(() => confirmRelogin()) 执行
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(confirmCount, 1)

  // 用户点取消：不跳转，且释放互斥锁
  rejectDialog(new Error('cancel'))
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(isRelogin.show, false)
  assert.equal(redirectTarget, '')

  // 后续再次收到 401 并点击重新登录：跳转 /login 且在整页卸载前保持 isRelogin.show = true 避免并发 401 叠弹
  await assert.rejects(() => handleUnauthorized({}), isAuthExpiredError)
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(confirmCount, 2)
  resolveDialog()
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(redirectTarget, '/login')
  assert.equal(isRelogin.show, true, '整页跳转前应保持互斥锁不释放，避免卸载前并发 401 二次闪烁弹窗')

  // 页面卸载前再到达一个并发 401 -> 不得再次弹窗
  await assert.rejects(() => handleUnauthorized({}), isAuthExpiredError)
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(confirmCount, 2)
})

test('confirmRelogin 同步抛错或 onRedirect 异常时自动释放互斥锁，不得永久卡死', async () => {
  mockDocument._clear()
  const isRelogin = { show: false }

  const handleSyncThrow = createUnauthorizedHandler({
    isRelogin,
    clearSession: () => {},
    getCurrentPath: () => '/rental/house',
    confirmRelogin: () => {
      throw new Error('sync dialog crash')
    },
    onRedirect: () => {}
  })

  await assert.rejects(() => handleSyncThrow({}), isAuthExpiredError)
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(isRelogin.show, false, 'confirmRelogin 同步抛错后必须释放 isRelogin.show')

  const handleRedirectThrow = createUnauthorizedHandler({
    isRelogin,
    clearSession: () => {},
    getCurrentPath: () => '/rental/house',
    confirmRelogin: () => Promise.resolve(),
    onRedirect: () => {
      throw new Error('redirect blocked')
    }
  })

  await assert.rejects(() => handleRedirectThrow({}), isAuthExpiredError)
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(isRelogin.show, false, 'onRedirect 异常时必须兜底释放 isRelogin.show')
})

test('isSilentAuthRequest 兼容顶层 silentAuth 与真实 AxiosHeaders 归一化字符串，normalizeSilentAuthConfig 剥离自定义请求头', () => {
  const axiosHeaders = new AxiosHeaders({ silentAuth: true, 'X-Custom': '1' })
  // 验证真实 axios 1.x 会将布尔值归一化为字符串 'true'
  assert.equal(axiosHeaders.get('silentAuth'), 'true')
  assert.equal(typeof axiosHeaders.get('silentAuth'), 'string')

  assert.equal(isSilentAuthRequest({ silentAuth: true }), true)
  assert.equal(isSilentAuthRequest({ silentAuth: false }), false)
  assert.equal(isSilentAuthRequest({ silentAuth: false, headers: axiosHeaders }), false)
  assert.equal(isSilentAuthRequest({ headers: axiosHeaders }), true)
  assert.equal(isSilentAuthRequest({ headers: AxiosHeaders.from({ silentAuth: 'true' }) }), true)
  assert.equal(isSilentAuthRequest({ headers: { silentAuth: true } }), true)
  assert.equal(isSilentAuthRequest({ headers: { silentAuth: 'true' } }), true)
  assert.equal(isSilentAuthRequest({ headers: { silentAuth: false } }), false)
  assert.equal(isSilentAuthRequest({}), false)
  assert.equal(isSilentAuthRequest(null), false)

  const normalized = normalizeSilentAuthConfig({ headers: axiosHeaders })
  assert.equal(normalized.silentAuth, true)
  assert.equal(normalized.headers.has('silentAuth'), false)
  assert.equal(normalized.headers.get('silentAuth'), undefined)
  assert.equal(normalized.headers.get('X-Custom'), '1')
})

test('真实 axios + AxiosHeaders 回归：受保护页残留过期 Token 时 silentAuth 不误弹确认框且不外发请求头，常规业务接口正常弹一次确认框', async () => {
  mockDocument._clear()
  setToken('expired-admin-token')
  const isRelogin = { show: false }
  let confirmCalls = 0
  let clearCalls = 0
  let rejectDialog
  const dispatchedHeaders = []

  const handleUnauthorized = createUnauthorizedHandler({
    isRelogin,
    clearSession: () => {
      clearCalls += 1
      removeToken()
    },
    getCurrentPath: () => '/rental/house',
    confirmRelogin: () => {
      confirmCalls += 1
      return new Promise((_, reject) => {
        rejectDialog = reject
      })
    },
    onRedirect: () => {}
  })

  const client = axios.create({
    adapter: async (config) => {
      const headerJson = typeof config.headers?.toJSON === 'function'
        ? config.headers.toJSON()
        : { ...(config.headers || {}) }
      dispatchedHeaders.push({
        url: config.url,
        hasSilentAuthHeader: typeof config.headers?.has === 'function'
          ? config.headers.has('silentAuth')
          : Object.keys(headerJson).some(k => k.toLowerCase() === 'silentauth'),
        headerKeys: Object.keys(headerJson).map(k => k.toLowerCase())
      })
      if (config.url === '/getRouters-http401') {
        const err = new axios.AxiosError('Request failed with status code 401', 'ERR_BAD_REQUEST', config, null, {
          status: 401,
          statusText: 'Unauthorized',
          headers: {},
          config,
          data: { code: 401, msg: '认证失败' }
        })
        throw err
      }
      return {
        status: 200,
        statusText: 'OK',
        headers: {},
        config,
        request: {},
        data: { code: 401, msg: '认证失败，无法访问系统资源' }
      }
    }
  })

  client.interceptors.request.use(config => normalizeSilentAuthConfig(config))
  client.interceptors.response.use(
    res => {
      if (res.data && res.data.code === 401) {
        return handleUnauthorized(res.config)
      }
      return res.data
    },
    error => {
      if (error && error.response && error.response.status === 401) {
        return handleUnauthorized(error.config)
      }
      return Promise.reject(error)
    }
  )

  // 1. 顶层 silentAuth: true（getInfo / getRouters 新写法）
  await assert.rejects(() => client.get('/getInfo', { silentAuth: true }), isAuthExpiredError)
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(confirmCalls, 0, '顶层 silentAuth: true 收到 401 时不得弹出确认框')
  assert.equal(isRelogin.show, false)
  assert.equal(getToken(), '')

  // 2. 兼容历史 headers.silentAuth: true（经 AxiosHeaders 归一化为字符串 'true'）
  setToken('expired-admin-token-2')
  await assert.rejects(() => client.get('/getRouters', { headers: { silentAuth: true } }), isAuthExpiredError)
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(confirmCalls, 0, '兼容 headers.silentAuth: true 经 AxiosHeaders 转换后仍不得误弹确认框')
  assert.equal(isRelogin.show, false)
  assert.equal(getToken(), '')

  // 3. HTTP 401 + 真实 AxiosHeaders 实例传入
  setToken('expired-admin-token-3')
  await assert.rejects(
    () => client.get('/getRouters-http401', { headers: new AxiosHeaders({ silentAuth: true }) }),
    isAuthExpiredError
  )
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(confirmCalls, 0, 'HTTP 401 下 AxiosHeaders.silentAuth 仍应静默放行')
  assert.equal(isRelogin.show, false)

  // 验证所有 silentAuth 请求发出时均未携带 silentAuth HTTP 请求头（避免 CORS 预检）
  assert.equal(dispatchedHeaders.length, 3)
  for (const item of dispatchedHeaders) {
    assert.equal(item.hasSilentAuthHeader, false, `${item.url} 不应将 silentAuth 作为 HTTP 请求头发出`)
    assert.equal(item.headerKeys.includes('silentauth'), false)
  }

  // 4. 兜底验证：即使未经过 request 拦截器剥离，res.config.headers 为真实 AxiosHeaders('true') 也能静默放行
  const rawClient = axios.create({
    adapter: async (config) => ({
      status: 200,
      statusText: 'OK',
      headers: {},
      config,
      request: {},
      data: { code: 401, msg: '认证失败' }
    })
  })
  rawClient.interceptors.response.use(res => {
    assert.equal(res.config.headers.get('silentAuth'), 'true')
    return handleUnauthorized(res.config)
  })
  await assert.rejects(() => rawClient.get('/getInfo-raw', { headers: { silentAuth: true } }), isAuthExpiredError)
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(confirmCalls, 0, '即使未剥离 header，auth.js 自身判定亦应兼容 AxiosHeaders 字符串 true')
  assert.equal(isRelogin.show, false)

  // 5. 常规业务接口（未开启 silentAuth）收到 401 仍正常弹出一次确认框
  setToken('expired-business-token')
  await assert.rejects(() => client.get('/rental/house/list'), isAuthExpiredError)
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(confirmCalls, 1, '受保护页常规业务接口 401 应正常弹出一次重新登录确认框')
  assert.equal(isRelogin.show, true)
  assert.equal(getToken(), '')
  assert.ok(clearCalls >= 5)

  // 取消确认框后互斥锁释放
  rejectDialog(new Error('cancel'))
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(isRelogin.show, false)
})

test('前端核心路由守卫、请求拦截、清会话与门户页面接线完整性检查', () => {
  const requestSrc = fs.readFileSync(path.join(srcDir, 'utils/request.js'), 'utf8')
  const permissionSrc = fs.readFileSync(path.join(srcDir, 'permission.js'), 'utf8')
  const permStoreSrc = fs.readFileSync(path.join(srcDir, 'store/modules/permission.js'), 'utf8')
  const userStoreSrc = fs.readFileSync(path.join(srcDir, 'store/modules/user.js'), 'utf8')
  const loginApiSrc = fs.readFileSync(path.join(srcDir, 'api/login.js'), 'utf8')
  const menuApiSrc = fs.readFileSync(path.join(srcDir, 'api/menu.js'), 'utf8')
  const detailSrc = fs.readFileSync(path.join(srcDir, 'views/portal/houseDetail.vue'), 'utf8')
  const myCenterSrc = fs.readFileSync(path.join(srcDir, 'views/portal/myCenter.vue'), 'utf8')

  assert.ok(requestSrc.includes('normalizeSilentAuthConfig(config)'))
  assert.ok(requestSrc.includes('handleUnauthorized(res.config)'))
  assert.ok(requestSrc.includes('error.response.status === 401'))
  assert.ok(requestSrc.includes('error.response.status === 503'))
  assert.ok(requestSrc.includes('return Promise.reject(error)'))
  assert.ok(!requestSrc.includes('Admin-Token'))

  // permission.js 必须彻底解耦 isRelogin.show，改用顶层 silentAuth 透传且不塞进 headers
  assert.ok(!permissionSrc.includes('isRelogin'), 'permission.js 不得读写全局 401 弹窗锁 isRelogin')
  assert.ok(permissionSrc.includes('silentAuth: true'))
  assert.ok(!permissionSrc.includes('headers: { silentAuth'), 'permission.js 应使用顶层 silentAuth 而非 headers.silentAuth')
  assert.ok(permissionSrc.includes('encodeURIComponent'))
  assert.ok(permissionSrc.includes('isWhiteListPath'))
  assert.ok(permissionSrc.includes('isAuthExpiredError'))

  // getInfo / getRouters 及对应 store 默认透传顶层 silentAuth，避免外发自定义请求头
  const headerSilentPattern = /headers\s*:\s*\{[^}]*silentAuth/
  assert.ok(loginApiSrc.includes('silentAuth: true'))
  assert.ok(!headerSilentPattern.test(loginApiSrc), 'login.js 不应将 silentAuth 放入 headers')
  assert.ok(menuApiSrc.includes('silentAuth: true'))
  assert.ok(!headerSilentPattern.test(menuApiSrc), 'menu.js 不应将 silentAuth 放入 headers')
  assert.ok(userStoreSrc.includes('silentAuth: true'))
  assert.ok(!headerSilentPattern.test(userStoreSrc), 'user store 不应将 silentAuth 放入 headers')
  assert.ok(permStoreSrc.includes('silentAuth: true'))
  assert.ok(!headerSilentPattern.test(permStoreSrc), 'permission store 不应将 silentAuth 放入 headers')

  // clearSession 必须同步清理动态路由、标签页与锁屏态
  assert.ok(permStoreSrc.includes('resetRoutes'))
  assert.ok(permStoreSrc.includes('reject(error)'))
  assert.ok(userStoreSrc.includes('resetRoutes()'))
  assert.ok(userStoreSrc.includes('delAllViews()'))
  assert.ok(userStoreSrc.includes('unlockScreen()'))

  assert.ok(detailSrc.includes('isAuthExpiredError'))
  assert.ok(detailSrc.includes('detailRequestSeq'))
  assert.ok(myCenterSrc.includes('isAuthExpiredError'))
  assert.ok(myCenterSrc.includes('actionLoading'))
})
