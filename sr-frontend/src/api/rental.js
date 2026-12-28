import request from '@/utils/request'

// ===== 门户公开只读接口（免登录） =====
export const listPublicCommunities = () => request({ url: '/portal/public/communities', method: 'get', headers: { isToken: false } })
export const listHotHouses = () => request({ url: '/portal/public/houses/hot', method: 'get', headers: { isToken: false } })
export const listPublicHouses = (params) => request({ url: '/portal/public/houses', method: 'get', params, headers: { isToken: false } })
export const getPublicHouse = (id) => request({ url: `/portal/public/houses/${id}`, method: 'get', headers: { isToken: false } })
export const getPublicSummary = () => request({ url: '/portal/public/summary', method: 'get', headers: { isToken: false } })

// ===== 门户登录态接口 =====
export const getMyFavorites = () => request({ url: '/portal/user/favorites', method: 'get' })
export const toggleFavorite = (houseId) => request({ url: `/portal/user/favorites/${houseId}`, method: 'post' })
export const getMyBookings = () => request({ url: '/portal/user/bookings', method: 'get' })
export const submitMyBooking = (data) => request({ url: '/portal/user/bookings', method: 'post', data })
export const cancelMyBooking = (id) => request({ url: `/portal/user/bookings/${id}/cancel`, method: 'put' })
export const getMyContracts = () => request({ url: '/portal/user/contracts', method: 'get' })
export const getMyBills = () => request({ url: '/portal/user/bills', method: 'get' })
export const payMyBill = (id, payMethod) => request({ url: `/portal/user/bills/${id}/pay`, method: 'put', data: { payMethod } })
export const getMyOrders = () => request({ url: '/portal/user/orders', method: 'get' })
export const submitMyOrder = (data) => request({ url: '/portal/user/orders', method: 'post', data })
export const getMyMessages = () => request({ url: '/portal/user/messages', method: 'get' })
export const markMessageRead = (id) => request({ url: `/portal/user/messages/${id}/read`, method: 'put' })
export const markAllMessagesRead = () => request({ url: '/portal/user/messages/readAll', method: 'put' })

// ===== 管理后台接口 =====
export const listCommunities = (params) => request({ url: '/rental/community/list', method: 'get', params })
export const addCommunity = (data) => request({ url: '/rental/community', method: 'post', data })
export const updateCommunity = (data) => request({ url: '/rental/community', method: 'put', data })
export const delCommunity = (id) => request({ url: `/rental/community/${id}`, method: 'delete' })

export const listHouses = (params) => request({ url: '/rental/house/list', method: 'get', params })
export const getHouse = (id) => request({ url: `/rental/house/${id}`, method: 'get' })
export const addHouse = (data) => request({ url: '/rental/house', method: 'post', data })
export const updateHouse = (data) => request({ url: '/rental/house', method: 'put', data })
export const delHouse = (id) => request({ url: `/rental/house/${id}`, method: 'delete' })

export const listBookings = (params) => request({ url: '/rental/booking/list', method: 'get', params })
export const auditBooking = (id, data) => request({ url: `/rental/booking/${id}/audit`, method: 'put', data })
export const listAudits = (params) => request({ url: '/rental/audit/list', method: 'get', params })

export const listContracts = (params) => request({ url: '/rental/contract/list', method: 'get', params })
export const addContract = (data) => request({ url: '/rental/contract', method: 'post', data })
export const terminateContract = (id) => request({ url: `/rental/contract/${id}/terminate`, method: 'put' })

export const listBills = (params) => request({ url: '/rental/bill/list', method: 'get', params })
export const addBill = (data) => request({ url: '/rental/bill', method: 'post', data })
export const payBill = (id, payMethod) => request({ url: `/rental/bill/${id}/pay`, method: 'put', data: { payMethod } })

export const listOrders = (params) => request({ url: '/rental/order/list', method: 'get', params })
export const addOrder = (data) => request({ url: '/rental/order', method: 'post', data })
export const updateOrder = (data) => request({ url: '/rental/order', method: 'put', data })

export const listDevices = (params) => request({ url: '/rental/device/list', method: 'get', params })
export const addDevice = (data) => request({ url: '/rental/device', method: 'post', data })
export const updateDevice = (data) => request({ url: '/rental/device', method: 'put', data })
export const delDevice = (id) => request({ url: `/rental/device/${id}`, method: 'delete' })

export const listAlertRules = (params) => request({ url: '/rental/alertRule/list', method: 'get', params })
export const addAlertRule = (data) => request({ url: '/rental/alertRule', method: 'post', data })
export const updateAlertRule = (data) => request({ url: '/rental/alertRule', method: 'put', data })
export const delAlertRule = (id) => request({ url: `/rental/alertRule/${id}`, method: 'delete' })

export const listDeviceData = (params) => request({ url: '/rental/deviceData/list', method: 'get', params })
export const reportDeviceData = (data) => request({ url: '/rental/deviceData/report', method: 'post', data })
export const handleDeviceAlert = (id, handleRemark) => request({ url: `/rental/deviceData/${id}/handle`, method: 'put', data: { handleRemark } })

export const getDashboardStats = () => request({ url: '/rental/dashboard/stats', method: 'get' })
export const getRedisSummary = () => request({ url: '/rental/dashboard/redis', method: 'get' })
export const flushBusinessCache = () => request({ url: '/rental/dashboard/redis/cache', method: 'delete' })
