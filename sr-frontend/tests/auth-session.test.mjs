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

test('公开白名单路径与 401 错误判定准确', () => {
  assert.deepEqual(PUBLIC_WHITE_LIST, ['/login', '/register', '/portal', '/portal/**'])
  assert.equal(isWhiteListPath('/login'), true)
  assert.equal(isWhiteListPath('/register?from=portal'), true)
  assert.equal(isWhiteListPath('/portal'), true)
  assert.equal(isWhiteListPath('/portal/house/12'), true)
  assert.equal(isWhiteListPath('/portal/my?tab=bills'), true)

  assert.equal(isWhiteListPath('/index'), false)
  assert.equal(isWhiteListPath('/rental/house'), false)
  assert.equal(isWhiteListPath('/system/user'), false)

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

test('后台受保护页并发 401 立即清会话且仅弹一次确认框，确认/取消后正确释放互斥锁', async () => {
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

  // 用户点取消：不跳转，且释放互斥锁
  rejectDialog(new Error('cancel'))
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(isRelogin.show, false)
  assert.equal(redirectTarget, '')

  // 后续再次收到 401 并点击重新登录：允许再次弹窗并跳转 /login
  await assert.rejects(() => handleUnauthorized({}), isAuthExpiredError)
  assert.equal(confirmCount, 2)
  resolveDialog()
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(isRelogin.show, false)
  assert.equal(redirectTarget, '/login')
})

test('前端核心路由守卫、请求拦截与门户页面接线完整性检查', () => {
  const requestSrc = fs.readFileSync(path.join(srcDir, 'utils/request.js'), 'utf8')
  const permissionSrc = fs.readFileSync(path.join(srcDir, 'permission.js'), 'utf8')
  const permStoreSrc = fs.readFileSync(path.join(srcDir, 'store/modules/permission.js'), 'utf8')
  const detailSrc = fs.readFileSync(path.join(srcDir, 'views/portal/houseDetail.vue'), 'utf8')
  const myCenterSrc = fs.readFileSync(path.join(srcDir, 'views/portal/myCenter.vue'), 'utf8')

  assert.ok(requestSrc.includes('handleUnauthorized(res.config)'))
  assert.ok(requestSrc.includes('error.response.status === 401'))
  assert.ok(!requestSrc.includes('Admin-Token'))
  assert.ok(permissionSrc.includes('isWhiteListPath'))
  assert.ok(permissionSrc.includes('isAuthExpiredError'))
  assert.ok(permStoreSrc.includes('reject(error)'))
  assert.ok(detailSrc.includes('isAuthExpiredError'))
  assert.ok(myCenterSrc.includes('isAuthExpiredError'))
})
