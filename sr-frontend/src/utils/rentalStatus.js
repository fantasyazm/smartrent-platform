/**
 * SmartRent 业务状态统一映射（避免多页面重复维护字典及渲染期反复构造临时对象）
 */
export const HOUSE_STATUS_TEXT = Object.freeze({
  '0': '待审核',
  '1': '空置上架',
  '2': '预约中',
  '3': '已出租',
  '4': '维护中'
})

export const HOUSE_STATUS_TAG = Object.freeze({
  '0': 'info',
  '1': 'success',
  '2': 'warning',
  '3': '',
  '4': 'danger'
})

export const BOOKING_STATUS_TEXT = Object.freeze({
  '0': '待审批',
  '1': '已确认',
  '2': '已完成',
  '3': '已驳回',
  '4': '已取消'
})

export const BOOKING_STATUS_TAG = Object.freeze({
  '0': 'warning',
  '1': 'success',
  '2': 'info',
  '3': 'danger',
  '4': 'info'
})

export const BILL_STATUS_TEXT = Object.freeze({
  '0': '待支付',
  '1': '已支付',
  '2': '已逾期',
  '3': '已作废'
})

export const BILL_STATUS_TAG = Object.freeze({
  '0': 'warning',
  '1': 'success',
  '2': 'danger',
  '3': 'info'
})

export const ORDER_STATUS_TEXT = Object.freeze({
  '0': '待接单',
  '1': '处理中',
  '2': '已完成',
  '3': '已取消'
})

export const ORDER_STATUS_TAG = Object.freeze({
  '0': 'danger',
  '1': 'warning',
  '2': 'success',
  '3': 'info'
})

export const houseStatusText = (status, fallback = '未知') => HOUSE_STATUS_TEXT[status] ?? fallback
export const houseStatusTag = (status) => HOUSE_STATUS_TAG[status] ?? ''
export const bookingStatusText = (status) => BOOKING_STATUS_TEXT[status] ?? status
export const bookingStatusTag = (status) => BOOKING_STATUS_TAG[status] ?? ''
export const billStatusText = (status) => BILL_STATUS_TEXT[status] ?? status
export const billStatusTag = (status) => BILL_STATUS_TAG[status] ?? 'warning'
export const orderStatusText = (status) => ORDER_STATUS_TEXT[status] ?? status
export const orderStatusTag = (status) => ORDER_STATUS_TAG[status] ?? 'info'
