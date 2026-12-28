import router from './router'
import { ElMessage } from 'element-plus'
import NProgress from 'nprogress'
import 'nprogress/nprogress.css'
import { getToken } from '@/utils/auth'
import { isHttp, isPathMatch } from '@/utils/validate'
import { isRelogin } from '@/utils/request'
import useUserStore from '@/store/modules/user'
import useLockStore from '@/store/modules/lock'
import useSettingsStore from '@/store/modules/settings'
import usePermissionStore from '@/store/modules/permission'

NProgress.configure({ showSpinner: false })

const whiteList = ['/login', '/register', '/portal', '/portal/**']

const isWhiteList = (path) => {
  return whiteList.some(pattern => isPathMatch(pattern, path))
}

router.beforeEach(async (to, from) => {
  NProgress.start()
  if (getToken()) {
    to.meta.title && useSettingsStore().setTitle(to.meta.title)
    const isLock = useLockStore().isLock
    if (to.path === '/login') {
      NProgress.done()
      return { path: '/' }
    }
    if (isWhiteList(to.path)) {
      if (to.path.startsWith('/portal') && useUserStore().roles.length === 0) {
        isRelogin.show = true
        try {
          await useUserStore().getInfo()
        } catch (err) {
          // 门户公开页不阻断浏览，静默清理失效 Token
          useUserStore().clearSession()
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
    if (useUserStore().roles.length === 0) {
      isRelogin.show = true
      try {
        // 拉取user_info信息
        await useUserStore().getInfo()
        isRelogin.show = false
        // 根据roles权限生成可访问的路由
        const accessRoutes = await usePermissionStore().generateRoutes()
        accessRoutes.forEach(route => {
          if (!isHttp(route.path)) {
            router.addRoute(route)
          }
        })
        // 租客等无看板权限角色登录进入默认首页时，自动引导至租客门户避免触发 403
        const perms = useUserStore().permissions || []
        const canViewDashboard = perms.includes('*:*:*') || perms.includes('sr:dashboard:view')
        if (!canViewDashboard && (to.path === '/' || to.path === '/index')) {
          return { path: '/portal', replace: true }
        }
        // 重新导航到目标路由，确保动态路由已注册
        return { ...to, replace: true }
      } catch (err) {
        await useUserStore().logOut()
        ElMessage.error(err)
        return { path: '/' }
      }
    }
    const perms = useUserStore().permissions || []
    const canViewDashboard = perms.includes('*:*:*') || perms.includes('sr:dashboard:view')
    if (!canViewDashboard && (to.path === '/' || to.path === '/index')) {
      return { path: '/portal', replace: true }
    }
    return true
  } else {
    // 没有token
    if (isWhiteList(to.path)) {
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
