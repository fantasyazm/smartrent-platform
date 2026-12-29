import router from './router'
import { ElMessage } from 'element-plus'
import NProgress from 'nprogress'
import 'nprogress/nprogress.css'
import { getToken, isWhiteListPath, isAuthExpiredError } from '@/utils/auth'
import { isHttp } from '@/utils/validate'
import { isRelogin } from '@/utils/request'
import useUserStore from '@/store/modules/user'
import useLockStore from '@/store/modules/lock'
import useSettingsStore from '@/store/modules/settings'
import usePermissionStore from '@/store/modules/permission'

NProgress.configure({ showSpinner: false })

router.beforeEach(async (to, from) => {
  NProgress.start()
  const userStore = useUserStore()
  const permissionStore = usePermissionStore()
  if (getToken()) {
    to.meta.title && useSettingsStore().setTitle(to.meta.title)
    const isLock = useLockStore().isLock
    if (to.path === '/login') {
      // 若内存已有登录态则跳转首页；否则先静默校验残留 Token，失效时自动清理并留在登录页
      if (userStore.roles.length > 0) {
        NProgress.done()
        return { path: '/' }
      }
      isRelogin.show = true
      try {
        await userStore.getInfo()
        NProgress.done()
        return { path: '/' }
      } catch (err) {
        userStore.clearSession()
        return true
      } finally {
        isRelogin.show = false
      }
    }
    if (isWhiteListPath(to.path)) {
      if (to.path.startsWith('/portal') && userStore.roles.length === 0) {
        isRelogin.show = true
        try {
          await userStore.getInfo()
        } catch (err) {
          // 门户公开页不阻断浏览，静默清理失效 Token，以游客身份正常展示
          userStore.clearSession()
        } finally {
          isRelogin.show = false
        }
      }
      return true
    }
    if (isLock && to.path !== '/lock') {
      NProgress.done()
      return { path: '/lock' }
    }
    if (!isLock && to.path === '/lock') {
      NProgress.done()
      return { path: '/' }
    }
    if (userStore.roles.length === 0 || permissionStore.sidebarRouters.length === 0) {
      isRelogin.show = true
      try {
        if (userStore.roles.length === 0) {
          // 拉取user_info信息
          await userStore.getInfo()
        }
        // 根据roles权限生成可访问的路由
        const accessRoutes = await permissionStore.generateRoutes()
        accessRoutes.forEach(route => {
          if (!isHttp(route.path)) {
            router.addRoute(route)
          }
        })
        // 租客等无看板权限角色登录进入默认首页时，自动引导至租客门户避免触发 403
        const perms = userStore.permissions || []
        const canViewDashboard = perms.includes('*:*:*') || perms.includes('sr:dashboard:view')
        if (!canViewDashboard && (to.path === '/' || to.path === '/index')) {
          return { path: '/portal', replace: true }
        }
        // 重新导航到目标路由，确保动态路由已注册
        return { ...to, replace: true }
      } catch (err) {
        if (isAuthExpiredError(err)) {
          // 启动或进入受保护页发现残留 Token 已过期/无效：静默清理并引导登录，不弹误导红框
          userStore.clearSession()
          NProgress.done()
          return `/login?redirect=${to.fullPath}`
        }
        await userStore.logOut()
        const errMsg = typeof err === 'string' ? err : (err && err.message) || '获取用户信息失败'
        ElMessage.error(errMsg)
        NProgress.done()
        return `/login?redirect=${to.fullPath}`
      } finally {
        // 确保异常分支也会释放 isRelogin 互斥标记，避免后续真实 401 弹窗被永久屏蔽
        isRelogin.show = false
      }
    }
    const perms = userStore.permissions || []
    const canViewDashboard = perms.includes('*:*:*') || perms.includes('sr:dashboard:view')
    if (!canViewDashboard && (to.path === '/' || to.path === '/index')) {
      return { path: '/portal', replace: true }
    }
    return true
  } else {
    // 没有token
    if (isWhiteListPath(to.path)) {
      // 在免登录白名单，直接进入
      return true
    }
    NProgress.done()
    return `/login?redirect=${to.fullPath}` // 否则全部重定向到登录页
  }
})

router.afterEach(() => {
  NProgress.done()
})
