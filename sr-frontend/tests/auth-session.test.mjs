import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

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
    { path: '/rental/house', config: { headers: { silentAuth: true } } }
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

test('前端核心路由守卫、请求拦截、清会话与门户页面接线完整性检查', () => {
  const requestSrc = fs.readFileSync(path.join(srcDir, 'utils/request.js'), 'utf8')
  const permissionSrc = fs.readFileSync(path.join(srcDir, 'permission.js'), 'utf8')
  const permStoreSrc = fs.readFileSync(path.join(srcDir, 'store/modules/permission.js'), 'utf8')
  const userStoreSrc = fs.readFileSync(path.join(srcDir, 'store/modules/user.js'), 'utf8')
  const loginApiSrc = fs.readFileSync(path.join(srcDir, 'api/login.js'), 'utf8')
  const menuApiSrc = fs.readFileSync(path.join(srcDir, 'api/menu.js'), 'utf8')
  const detailSrc = fs.readFileSync(path.join(srcDir, 'views/portal/houseDetail.vue'), 'utf8')
  const myCenterSrc = fs.readFileSync(path.join(srcDir, 'views/portal/myCenter.vue'), 'utf8')

  assert.ok(requestSrc.includes('handleUnauthorized(res.config)'))
  assert.ok(requestSrc.includes('error.response.status === 401'))
  assert.ok(requestSrc.includes('error.response.status === 503'))
  assert.ok(requestSrc.includes('return Promise.reject(error)'))
  assert.ok(!requestSrc.includes('Admin-Token'))

  // permission.js 必须彻底解耦 isRelogin.show，改用 silentAuth 透传
  assert.ok(!permissionSrc.includes('isRelogin'), 'permission.js 不得读写全局 401 弹窗锁 isRelogin')
  assert.ok(permissionSrc.includes('silentAuth: true'))
  assert.ok(permissionSrc.includes('encodeURIComponent'))
  assert.ok(permissionSrc.includes('isWhiteListPath'))
  assert.ok(permissionSrc.includes('isAuthExpiredError'))

  // getInfo / getRouters 默认透传 silentAuth
  assert.ok(loginApiSrc.includes('silentAuth: true'))
  assert.ok(menuApiSrc.includes('silentAuth: true'))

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
