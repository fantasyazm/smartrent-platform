import request from '@/utils/request'

// 获取路由（默认启用顶层 silentAuth，由路由守卫统一处理 401，不与后台弹窗互斥锁耦合）
export const getRouters = (config = {}) => {
  return request({
    url: '/getRouters',
    method: 'get',
    silentAuth: true,
    ...config
  })
}
