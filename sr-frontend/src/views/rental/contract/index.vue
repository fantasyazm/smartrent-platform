<template>
  <div class="app-container">
    <el-form :inline="true" :model="query" class="mb12">
      <el-form-item label="租客">
        <el-input v-model="query.tenantName" placeholder="输入租客姓名" clearable @keyup.enter="load" />
      </el-form-item>
      <el-form-item>
        <el-button type="primary" color="#18181B" @click="load">查询</el-button>
        <el-button @click="openNew">新建签约（自动出账单）</el-button>
      </el-form-item>
    </el-form>

    <el-table :data="list" border stripe>
      <el-table-column prop="contractNo" label="合同编号" width="150" />
      <el-table-column prop="houseTitle" label="房源" min-width="200" />
      <el-table-column prop="tenantName" label="租客" width="95" />
      <el-table-column prop="tenantPhone" label="联系电话" width="125" />
      <el-table-column prop="startDate" label="起租日" width="105" />
      <el-table-column prop="endDate" label="到期日" width="105" />
      <el-table-column prop="monthlyRent" label="月租(元)" width="90" />
      <el-table-column prop="deposit" label="押金(元)" width="90" />
      <el-table-column prop="payCycle" label="周期" width="95" />
      <el-table-column label="状态" width="85">
        <template #default="{ row }">
          <el-tag :type="row.status === '1' ? 'success' : 'info'">{{ row.status === '1' ? '履行中' : row.status === '3' ? '已退租' : '其他' }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="100" fixed="right">
        <template #default="{ row }">
          <el-button v-if="row.status === '1'" link type="danger" @click="doTerm(row.contractId)">办理退租</el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog v-model="open" title="新建租约合同（自动置为已出租并生成押金/首期账单）" width="540px">
      <el-form ref="formRef" :model="form" :rules="formRules" label-width="92px">
        <el-form-item label="签约房源" prop="houseId">
          <el-select v-model="form.houseId" filterable placeholder="请选择空置上架房源" style="width: 100%">
            <el-option v-for="h in houses" :key="h.houseId" :label="`${h.title}（¥${h.rentPrice}/月）`" :value="h.houseId" />
          </el-select>
        </el-form-item>
        <el-form-item label="选择租客" prop="tenantId">
          <el-select
            v-model="form.tenantId"
            filterable
            allow-create
            default-first-option
            placeholder="选择租客账号或直接输入租客 ID"
            style="width: 100%"
            @change="handleTenantChange"
          >
            <el-option
              v-for="t in tenantOptions"
              :key="t.userId"
              :label="t.label"
              :value="t.userId"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="租客姓名" prop="tenantName">
          <el-input v-model="form.tenantName" placeholder="选择租客自动回填或手动输入" />
        </el-form-item>
        <el-form-item label="联系电话" prop="tenantPhone">
          <el-input v-model="form.tenantPhone" placeholder="请输入 11 位手机号码" />
        </el-form-item>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="起租日" prop="startDate">
              <el-date-picker v-model="form.startDate" type="date" value-format="YYYY-MM-DD" placeholder="选择起租日" style="width: 100%" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="到期日" prop="endDate">
              <el-date-picker v-model="form.endDate" type="date" value-format="YYYY-MM-DD" placeholder="选择到期日" style="width: 100%" />
            </el-form-item>
          </el-col>
        </el-row>
        <el-form-item label="支付方式" prop="payCycle">
          <el-select v-model="form.payCycle" placeholder="请选择支付方式" style="width: 100%">
            <el-option label="押一付一" value="押一付一" />
            <el-option label="押一付三" value="押一付三" />
            <el-option label="押一付六" value="押一付六" />
          </el-select>
        </el-form-item>
        <el-form-item label="合同备注" prop="remark">
          <el-input v-model="form.remark" type="textarea" :rows="2" placeholder="可选填写费用约定或交房说明" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="open = false">取消</el-button>
        <el-button type="primary" color="#18181B" :loading="saving" @click="save">确认签约</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, nextTick, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { listContracts, addContract, terminateContract, listHouses, listBookings } from '@/api/rental'
import { listUser } from '@/api/system/user'
import useUserStore from '@/store/modules/user'

const userStore = useUserStore()
const query = ref({ tenantName: '' })
const list = ref([])
const houses = ref([])
const tenantOptions = ref([])
const open = ref(false)
const saving = ref(false)
const formRef = ref(null)
const form = ref({})

const DEMO_TENANTS = [
  { userId: 102, userName: 'tenant1', nickName: '陈晓宇', phonenumber: '13900002001' },
  { userId: 103, userName: 'tenant2', nickName: '苏念', phonenumber: '13900002002' }
]

const cleanNickName = (raw) => String(raw || '').replace(/（.*?）/g, '').trim()

const validateTenantId = (rule, value, callback) => {
  if (value === undefined || value === null || value === '') {
    callback(new Error('请选择租客或输入租客 ID'))
    return
  }
  const num = Number(value)
  if (!Number.isInteger(num) || num <= 0) {
    callback(new Error('租客 ID 必须为正整数'))
    return
  }
  callback()
}

const validateEndDate = (rule, value, callback) => {
  if (!value) {
    callback(new Error('请选择到期日期'))
    return
  }
  if (form.value.startDate && value <= form.value.startDate) {
    callback(new Error('到期日期必须晚于起租日期'))
    return
  }
  callback()
}

const formRules = {
  houseId: [{ required: true, message: '请选择签约房源', trigger: 'change' }],
  tenantId: [{ required: true, validator: validateTenantId, trigger: 'change' }],
  tenantName: [{ required: true, message: '请输入租客姓名', trigger: 'blur' }],
  tenantPhone: [
    { required: true, message: '请输入联系电话', trigger: 'blur' },
    { pattern: /^1\d{10}$/, message: '请输入 11 位有效手机号码', trigger: 'blur' }
  ],
  startDate: [{ required: true, message: '请选择起租日期', trigger: 'change' }],
  endDate: [{ required: true, validator: validateEndDate, trigger: 'change' }],
  payCycle: [{ required: true, message: '请选择支付方式', trigger: 'change' }]
}

const buildTenantOptions = async (contractsData = []) => {
  const map = new Map()
  const putOption = ({ userId, userName, nickName, phonenumber }) => {
    const id = Number(userId)
    if (!Number.isInteger(id) || id <= 0) return
    const displayNick = cleanNickName(nickName) || userName || `租客#${id}`
    const exist = map.get(id)
    const phone = phonenumber || exist?.phonenumber || ''
    const uname = userName || exist?.userName || ''
    const extra = [uname, phone, `ID:${id}`].filter(Boolean).join(' / ')
    map.set(id, {
      userId: id,
      userName: uname,
      nickName: displayNick,
      phonenumber: phone,
      label: `${displayNick}（${extra}）`
    })
  }

  // 1. 预置演示租客（确保无系统用户查询权限时演示依然直观）
  DEMO_TENANTS.forEach(putOption)

  // 2. 复用后端现有用户查询接口（仅当具备 system:user:list 权限时调用，避免房东角色触发 403）
  const perms = userStore.permissions || []
  const canQueryUsers = perms.includes('*:*:*') || perms.includes('system:user:list')
  if (canQueryUsers) {
    try {
      const userRes = await listUser({ pageNum: 1, pageSize: 100 })
      const rows = userRes.rows || []
      rows.forEach((u) => {
        if (u.userId === 1) return
        putOption({
          userId: u.userId,
          userName: u.userName,
          nickName: u.nickName,
          phonenumber: u.phonenumber
        })
      })
    } catch {
      // 忽略权限或网络波动，继续使用下方历史单据与演示租客兜底
    }
  }

  // 3. 补充来自预约单与现有合同的真实租客信息
  try {
    const bookingRes = await listBookings({})
    ;(bookingRes.data || []).forEach((b) => {
      putOption({ userId: b.tenantId, nickName: b.tenantName, phonenumber: b.tenantPhone })
    })
  } catch {
    // 忽略
  }
  contractsData.forEach((c) => {
    putOption({ userId: c.tenantId, nickName: c.tenantName, phonenumber: c.tenantPhone })
  })

  tenantOptions.value = Array.from(map.values()).sort((a, b) => a.userId - b.userId)
}

const handleTenantChange = (val) => {
  const numId = Number(val)
  const matched = tenantOptions.value.find(item => item.userId === numId)
  if (matched) {
    form.value.tenantId = matched.userId
    form.value.tenantName = matched.nickName
    if (matched.phonenumber) {
      form.value.tenantPhone = matched.phonenumber
    }
  }
}

const load = async () => {
  const [cRes, hRes] = await Promise.all([listContracts(query.value), listHouses({ status: '1' })])
  list.value = cRes.data || []
  houses.value = hRes.data || []
  await buildTenantOptions(list.value)
}

const openNew = () => {
  const defaultTenant = tenantOptions.value.find(t => t.userId === 102) || tenantOptions.value[0]
  const today = new Date()
  const nextYear = new Date(today)
  nextYear.setFullYear(today.getFullYear() + 1)
  nextYear.setDate(nextYear.getDate() - 1)
  form.value = {
    houseId: houses.value[0]?.houseId,
    tenantId: defaultTenant?.userId ?? 102,
    tenantName: defaultTenant?.nickName || '陈晓宇',
    tenantPhone: defaultTenant?.phonenumber || '13900002001',
    startDate: today.toISOString().slice(0, 10),
    endDate: nextYear.toISOString().slice(0, 10),
    payCycle: '押一付三',
    remark: ''
  }
  open.value = true
  nextTick(() => formRef.value?.clearValidate())
}

const save = async () => {
  if (!formRef.value) return
  try {
    await formRef.value.validate()
  } catch {
    return
  }
  saving.value = true
  try {
    await addContract({
      ...form.value,
      tenantId: Number(form.value.tenantId)
    })
    ElMessage.success('签约成功，房源已置为已出租并自动生成押金与首期账单')
    open.value = false
    await load()
  } finally {
    saving.value = false
  }
}

const doTerm = async (id) => {
  try {
    await ElMessageBox.confirm('确认办理退租？房源将恢复空置上架并更新 Redis 缓存。', '提示', { type: 'warning' })
  } catch {
    return
  }
  await terminateContract(id)
  ElMessage.success('退租完成')
  await load()
}

onMounted(load)
</script>
