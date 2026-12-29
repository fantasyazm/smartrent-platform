<template>
  <div class="sr-portal">
    <PortalHeader subtitle="我的空间" @logged-out="clearLocalData">
      <template #links>
        <button class="sr-btn-ghost" @click="router.push('/portal')">返回首页</button>
      </template>
    </PortalHeader>

    <main class="sr-container">
      <div v-if="!isLoggedIn" class="sr-card login-prompt">
        <h2>登录后查看您的收藏、预约、合同与账单</h2>
        <p>演示租客账号：<code>tenant1 / 123456</code>；管理员：<code>admin / admin123</code></p>
        <button class="sr-btn-dark" @click="router.push({ path: '/login', query: { redirect: '/portal/my' } })">前往登录</button>
      </div>

      <div v-else class="sr-card panel-box">
        <div class="account-bar">
          <div class="account-meta">
            <div class="account-avatar">{{ accountInitial }}</div>
            <div>
              <div class="account-name">{{ userStore.nickName || userStore.name || '已登录用户' }}</div>
              <div class="account-sub">账号：{{ userStore.name || '-' }} · 可随时查看收藏、预约、合同与账单</div>
            </div>
          </div>
          <div class="account-actions">
            <button class="sr-btn-outline" @click="loadAll">刷新数据</button>
            <button class="sr-btn-danger-outline" @click="doLogout">退出登录</button>
          </div>
        </div>
        <el-tabs v-model="activeTab">
          <el-tab-pane label="我的预约" name="bookings">
            <el-table :data="bookings" stripe>
              <el-table-column prop="bookingNo" label="预约编号" width="160" />
              <el-table-column prop="houseTitle" label="房源" min-width="200" />
              <el-table-column prop="visitDate" label="日期" width="110" />
              <el-table-column prop="timeSlot" label="时段" width="120" />
              <el-table-column label="状态" width="100">
                <template #default="{ row }">
                  <el-tag :type="bookingTag(row.status)">{{ bookingText(row.status) }}</el-tag>
                </template>
              </el-table-column>
              <el-table-column prop="auditRemark" label="审核备注" min-width="160" />
              <el-table-column label="操作" width="100">
                <template #default="{ row }">
                  <el-button v-if="row.status === '0' || row.status === '1'" link type="danger" @click="doCancel(row.bookingId)">取消</el-button>
                </template>
              </el-table-column>
            </el-table>
          </el-tab-pane>

          <el-tab-pane label="我的收藏" name="favorites">
            <div v-if="favorites.length === 0" class="empty">暂无收藏房源</div>
            <div v-else class="fav-grid">
              <div v-for="h in favorites" :key="h.houseId" class="sr-card fav-item" @click="router.push(`/portal/house/${h.houseId}`)">
                <img :src="h.coverUrl" :alt="h.title" />
                <div class="fav-info">
                  <div class="fav-title">{{ h.title }}</div>
                  <div class="sr-price">¥{{ h.rentPrice }}/月</div>
                </div>
              </div>
            </div>
          </el-tab-pane>

          <el-tab-pane label="我的合同" name="contracts">
            <el-table :data="contracts" stripe>
              <el-table-column prop="contractNo" label="合同编号" width="160" />
              <el-table-column prop="houseTitle" label="房源" min-width="200" />
              <el-table-column prop="startDate" label="起租日" width="110" />
              <el-table-column prop="endDate" label="到期日" width="110" />
              <el-table-column prop="monthlyRent" label="月租(元)" width="100" />
              <el-table-column prop="payCycle" label="支付方式" width="100" />
              <el-table-column label="状态" width="90">
                <template #default="{ row }">{{ row.status === '1' ? '履行中' : row.status === '3' ? '已退租' : '其他' }}</template>
              </el-table-column>
            </el-table>
          </el-tab-pane>

          <el-tab-pane label="我的账单" name="bills">
            <el-table :data="bills" stripe>
              <el-table-column prop="billNo" label="账单号" width="140" />
              <el-table-column prop="houseTitle" label="房源" min-width="180" />
              <el-table-column prop="billType" label="类型" width="80" />
              <el-table-column prop="billPeriod" label="账期" width="120" />
              <el-table-column prop="amount" label="金额(元)" width="100" />
              <el-table-column prop="dueDate" label="应缴日" width="110" />
              <el-table-column label="状态" width="90">
                <template #default="{ row }">
                  <el-tag :type="row.status === '1' ? 'success' : row.status === '2' ? 'danger' : 'warning'">
                    {{ { '0': '待支付', '1': '已支付', '2': '已逾期', '3': '已作废' }[row.status] }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column label="操作" width="120">
                <template #default="{ row }">
                  <el-button v-if="row.status === '0' || row.status === '2'" size="small" type="primary" color="#18181B" @click="doPay(row.billId)">模拟缴费</el-button>
                </template>
              </el-table-column>
            </el-table>
          </el-tab-pane>

          <el-tab-pane label="报修与保洁" name="orders">
            <div style="margin-bottom: 12px">
              <el-button type="primary" color="#18181B" @click="orderDialog = true">发起报修/保洁</el-button>
            </div>
            <el-table :data="orders" stripe>
              <el-table-column prop="orderNo" label="工单号" width="150" />
              <el-table-column prop="serviceType" label="服务类型" width="100" />
              <el-table-column prop="urgency" label="紧急度" width="80" />
              <el-table-column prop="description" label="问题描述" min-width="200" />
              <el-table-column prop="assigneeName" label="处理人" width="90" />
              <el-table-column label="状态" width="90">
                <template #default="{ row }">
                  <el-tag>{{ { '0': '待接单', '1': '处理中', '2': '已完成', '3': '已取消' }[row.status] }}</el-tag>
                </template>
              </el-table-column>
            </el-table>
          </el-tab-pane>

          <el-tab-pane :label="`站内消息 (${unread})`" name="messages">
            <div style="margin-bottom: 12px" v-if="unread > 0">
              <el-button size="small" @click="doReadAll">全部标为已读</el-button>
            </div>
            <div v-for="m in messages" :key="m.messageId" class="msg-item" :class="{ unread: m.isRead === '0' }">
              <div class="msg-head">
                <strong>{{ m.title }}</strong>
                <span>{{ m.createTime }}</span>
              </div>
              <p>{{ m.content }}</p>
            </div>
          </el-tab-pane>
        </el-tabs>
      </div>
    </main>

    <el-dialog v-model="orderDialog" title="提交报修/保洁工单" width="460px">
      <el-form :model="orderForm" label-width="84px">
        <el-form-item label="服务类型">
          <el-select v-model="orderForm.serviceType" style="width: 100%">
            <el-option v-for="t in ['家电维修','水电管道','智能门锁','日常保洁','深度除螨','宽带网络','搬家协助']" :key="t" :label="t" :value="t" />
          </el-select>
        </el-form-item>
        <el-form-item label="紧急程度">
          <el-radio-group v-model="orderForm.urgency">
            <el-radio value="常规">常规</el-radio>
            <el-radio value="紧急">紧急</el-radio>
            <el-radio value="预约">预约</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="关联房源">
          <el-select v-model="orderForm.houseId" placeholder="选择房源（可选）" clearable style="width: 100%">
            <el-option v-for="h in contracts" :key="h.houseId" :label="h.houseTitle" :value="h.houseId" />
          </el-select>
        </el-form-item>
        <el-form-item label="期望时间">
          <el-input v-model="orderForm.expectTime" placeholder="例如：2026-12-23 15:00" />
        </el-form-item>
        <el-form-item label="问题描述">
          <el-input v-model="orderForm.description" type="textarea" :rows="3" placeholder="请描述具体故障或保洁需求" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="orderDialog = false">取消</el-button>
        <el-button type="primary" color="#18181B" @click="doSubmitOrder">提交工单</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, computed, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import useUserStore from '@/store/modules/user'
import useTagsViewStore from '@/store/modules/tagsView'
import { isAuthExpiredError } from '@/utils/auth'
import PortalHeader from './components/PortalHeader.vue'
import {
  getMyBookings, cancelMyBooking, getMyFavorites, getMyContracts,
  getMyBills, payMyBill, getMyOrders, submitMyOrder, getMyMessages, markAllMessagesRead
} from '@/api/rental'

const router = useRouter()
const userStore = useUserStore()
const tagsViewStore = useTagsViewStore()
const activeTab = ref('bookings')
const isLoggedIn = computed(() => Boolean(userStore.token))
const accountInitial = computed(() => (userStore.nickName || userStore.name || 'U').slice(0, 1).toUpperCase())
const bookings = ref([])
const favorites = ref([])
const contracts = ref([])
const bills = ref([])
const orders = ref([])
const messages = ref([])
const unread = ref(0)
const orderDialog = ref(false)
const actionLoading = ref(false)
const orderForm = ref({ serviceType: '家电维修', urgency: '常规', houseId: undefined, expectTime: '', description: '' })

const bookingText = (s) => ({ '0': '待审批', '1': '已确认', '2': '已完成', '3': '已驳回', '4': '已取消' }[s] || s)
const bookingTag = (s) => ({ '0': 'warning', '1': 'success', '2': 'info', '3': 'danger', '4': 'info' }[s] || '')

const clearLocalData = () => {
  bookings.value = []
  favorites.value = []
  contracts.value = []
  bills.value = []
  orders.value = []
  messages.value = []
  unread.value = 0
}

const loadAll = async () => {
  if (!isLoggedIn.value) {
    clearLocalData()
    return
  }
  try {
    const [b, f, c, bl, o, m] = await Promise.all([
      getMyBookings(), getMyFavorites(), getMyContracts(), getMyBills(), getMyOrders(), getMyMessages()
    ])
    bookings.value = b.data || []
    favorites.value = f.data || []
    contracts.value = c.data || []
    bills.value = bl.data || []
    orders.value = o.data || []
    messages.value = m.data?.list || []
    unread.value = m.data?.unread || 0
  } catch (err) {
    if (isAuthExpiredError(err)) {
      clearLocalData()
    }
  }
}

const doLogout = async () => {
  try {
    await ElMessageBox.confirm('确定退出当前登录账号吗？', '退出登录', {
      confirmButtonText: '确定退出',
      cancelButtonText: '取消',
      type: 'warning'
    })
  } catch {
    return
  }
  await userStore.logOut()
  tagsViewStore.delAllViews()
  clearLocalData()
  ElMessage.success('已退出登录')
}

const handleWriteAuthError = (err) => {
  if (isAuthExpiredError(err)) {
    clearLocalData()
    ElMessage.warning('登录状态已过期，请重新登录后操作')
    router.push({ path: '/login', query: { redirect: '/portal/my' } })
  }
}

const doCancel = async (id) => {
  if (actionLoading.value) return
  actionLoading.value = true
  try {
    await cancelMyBooking(id)
    ElMessage.success('已取消预约并释放时段锁')
    await loadAll()
  } catch (err) {
    handleWriteAuthError(err)
  } finally {
    actionLoading.value = false
  }
}

const doPay = async (id) => {
  if (actionLoading.value) return
  actionLoading.value = true
  try {
    await payMyBill(id, '微信支付（模拟）')
    ElMessage.success('账单模拟缴费成功')
    await loadAll()
  } catch (err) {
    handleWriteAuthError(err)
  } finally {
    actionLoading.value = false
  }
}

const doSubmitOrder = async () => {
  if (actionLoading.value) return
  if (!orderForm.value.description.trim()) return ElMessage.warning('请填写问题描述')
  actionLoading.value = true
  try {
    await submitMyOrder(orderForm.value)
    ElMessage.success('工单提交成功')
    orderDialog.value = false
    orderForm.value = { serviceType: '家电维修', urgency: '常规', houseId: undefined, expectTime: '', description: '' }
    await loadAll()
  } catch (err) {
    handleWriteAuthError(err)
  } finally {
    actionLoading.value = false
  }
}

const doReadAll = async () => {
  if (actionLoading.value) return
  actionLoading.value = true
  try {
    await markAllMessagesRead()
    await loadAll()
  } catch (err) {
    handleWriteAuthError(err)
  } finally {
    actionLoading.value = false
  }
}

watch(
  () => userStore.token,
  (tk) => {
    if (tk) loadAll()
    else clearLocalData()
  },
  { immediate: true }
)
</script>

<style lang="scss" scoped>
@use '@/styles/smartrent-portal.scss' as *;
.login-prompt { padding: 64px 24px; text-align: center; }
.login-prompt h2 { margin: 0 0 8px; }
.login-prompt p { color: var(--ink-muted); margin-bottom: 20px; }
.panel-box { padding: 24px; }
.account-bar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 16px;
  padding: 14px 18px;
  margin-bottom: 18px;
  background: var(--bg-canvas);
  border: 1px solid var(--border-subtle);
  border-radius: 14px;
  flex-wrap: wrap;
}
.account-meta { display: flex; align-items: center; gap: 12px; }
.account-avatar {
  width: 40px;
  height: 40px;
  border-radius: 50%;
  background: var(--ink-primary);
  color: #FFFFFF;
  display: flex;
  align-items: center;
  justify-content: center;
  font-weight: 700;
  font-size: 16px;
}
.account-name { font-size: 16px; font-weight: 600; color: var(--ink-primary); }
.account-sub { font-size: 12px; color: var(--ink-muted); margin-top: 2px; }
.account-actions { display: flex; gap: 10px; align-items: center; }
.sr-btn-danger-outline {
  background: var(--bg-surface);
  color: var(--danger);
  border: 1px solid #F2CACA;
  padding: 8px 16px;
  border-radius: 999px;
  font-size: 14px;
  cursor: pointer;
  transition: all 0.2s ease;
}
.sr-btn-danger-outline:hover {
  background: var(--danger-bg);
  border-color: var(--danger);
}
.fav-grid { display: grid; grid-template-columns: repeat(3, 1fr); gap: 16px; }
.fav-item { overflow: hidden; cursor: pointer; }
.fav-item img { width: 100%; height: 150px; object-fit: cover; }
.fav-info { padding: 12px; }
.fav-title { font-weight: 600; margin-bottom: 6px; font-size: 14px; }
.msg-item { padding: 14px 16px; border: 1px solid var(--border-subtle); border-radius: 12px; margin-bottom: 10px; background: var(--bg-canvas); }
.msg-item.unread { border-color: var(--accent); background: var(--accent-soft); }
.msg-head { display: flex; justify-content: space-between; font-size: 13px; margin-bottom: 4px; }
.msg-head span { color: var(--ink-muted); font-size: 12px; }
.msg-item p { margin: 0; font-size: 13px; color: var(--ink-secondary); }
.empty { text-align: center; padding: 36px; color: var(--ink-muted); }
</style>
