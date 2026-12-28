<template>
  <div class="app-container">
    <el-form :inline="true" :model="query" class="mb12">
      <el-form-item label="设备名称">
        <el-input v-model="query.deviceName" placeholder="输入设备名称" clearable style="width: 180px" @keyup.enter="load" />
      </el-form-item>
      <el-form-item label="设备类型">
        <el-select v-model="query.deviceType" placeholder="全部类型" clearable style="width: 140px">
          <el-option label="智能门锁" value="smart_lock" />
          <el-option label="智能电表" value="electric_meter" />
          <el-option label="智能水表" value="water_meter" />
        </el-select>
      </el-form-item>
      <el-form-item label="在线状态">
        <el-select v-model="query.onlineStatus" placeholder="全部状态" clearable style="width: 120px">
          <el-option label="在线" value="1" />
          <el-option label="离线" value="0" />
        </el-select>
      </el-form-item>
      <el-form-item>
        <el-button type="primary" color="#18181B" @click="load">查询</el-button>
        <el-button @click="openForm()">新增设备</el-button>
      </el-form-item>
    </el-form>

    <el-table :data="list" border stripe>
      <el-table-column prop="deviceCode" label="编码" width="110" />
      <el-table-column prop="deviceName" label="设备名称" min-width="180" />
      <el-table-column label="类型" width="95">
        <template #default="{ row }">{{ typeMap[row.deviceType] || row.deviceType }}</template>
      </el-table-column>
      <el-table-column prop="houseTitle" label="关联房源" min-width="190" />
      <el-table-column prop="locationDesc" label="安装位置" width="110" />
      <el-table-column prop="batteryPct" label="电量(%)" width="85" />
      <el-table-column label="在线状态" width="90">
        <template #default="{ row }">
          <el-tag :type="row.onlineStatus === '1' ? 'success' : 'danger'">{{ row.onlineStatus === '1' ? '在线' : '离线' }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="lastValue" label="最新读数" width="120" />
      <el-table-column label="操作" width="220" fixed="right">
        <template #default="{ row }">
          <el-button link type="warning" @click="openReport(row)">模拟异常上报</el-button>
          <el-button link type="primary" @click="openForm(row)">编辑</el-button>
          <el-button link type="danger" @click="doDel(row)">删除</el-button>
        </template>
      </el-table-column>
    </el-table>

    <!-- 新增/编辑智能设备弹窗 -->
    <el-dialog v-model="formOpen" :title="form.deviceId ? '编辑智能设备' : '新增智能设备'" width="540px">
      <el-form ref="formRef" :model="form" :rules="formRules" label-width="92px">
        <el-form-item label="设备编码" prop="deviceCode">
          <el-input
            v-model="form.deviceCode"
            placeholder="例如：LK-1009 / EM-2003"
            :disabled="Boolean(form.deviceId)"
          />
        </el-form-item>
        <el-form-item label="设备名称" prop="deviceName">
          <el-input v-model="form.deviceName" placeholder="例如：智能门锁-梧桐里1205" />
        </el-form-item>
        <el-form-item label="设备类型" prop="deviceType">
          <el-select
            v-model="form.deviceType"
            placeholder="请选择设备类型"
            style="width: 100%"
            :disabled="Boolean(form.deviceId)"
          >
            <el-option label="智能门锁" value="smart_lock" />
            <el-option label="智能电表" value="electric_meter" />
            <el-option label="智能水表" value="water_meter" />
          </el-select>
        </el-form-item>
        <el-form-item label="关联房源" prop="houseId">
          <el-select
            v-model="form.houseId"
            filterable
            placeholder="请选择关联房源"
            style="width: 100%"
            :disabled="Boolean(form.deviceId)"
          >
            <el-option v-for="h in houses" :key="h.houseId" :label="`${h.title}（${h.buildingNo || ''}${h.roomNo || ''}）`" :value="h.houseId" />
          </el-select>
        </el-form-item>
        <el-form-item label="安装位置" prop="locationDesc">
          <el-input v-model="form.locationDesc" placeholder="例如：入户门 / 玄关强电箱 / 卫生间水井" />
        </el-form-item>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="电量(%)" prop="batteryPct">
              <el-input-number v-model="form.batteryPct" :min="0" :max="100" style="width: 100%" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="在线状态" prop="onlineStatus">
              <el-select v-model="form.onlineStatus" style="width: 100%">
                <el-option label="在线" value="1" />
                <el-option label="离线" value="0" />
              </el-select>
            </el-form-item>
          </el-col>
        </el-row>
        <el-form-item label="最新读数" prop="lastValue">
          <el-input v-model="form.lastValue" placeholder="例如：95% / 12.4 kWh/日" />
        </el-form-item>
        <el-form-item label="备注" prop="remark">
          <el-input v-model="form.remark" type="textarea" :rows="2" placeholder="可选填写设备运维说明" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="formOpen = false">取消</el-button>
        <el-button type="primary" color="#18181B" :loading="saving" @click="saveDevice">保存</el-button>
      </template>
    </el-dialog>

    <!-- 模拟异常上报弹窗 -->
    <el-dialog v-model="reportOpen" title="模拟 IoT 设备上报（自动匹配 sr_alert_rule 触发告警）" width="460px">
      <el-form ref="reportFormRef" :model="reportForm" :rules="reportRules" label-width="90px">
        <el-form-item label="指标名称" prop="metricName">
          <el-input v-model="reportForm.metricName" placeholder="如：电量 / 日用电量 / 日用水量" />
        </el-form-item>
        <el-form-item label="上报数值" prop="metricValue">
          <el-input-number v-model="reportForm.metricValue" :precision="2" style="width: 100%" />
        </el-form-item>
        <el-form-item label="单位" prop="unit">
          <el-input v-model="reportForm.unit" placeholder="如：% / kWh / 吨" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="reportOpen = false">取消</el-button>
        <el-button type="primary" color="#18181B" :loading="reporting" @click="doReport">发送上报</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, nextTick, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { listDevices, addDevice, updateDevice, delDevice, listHouses, reportDeviceData } from '@/api/rental'

const typeMap = { smart_lock: '智能门锁', electric_meter: '智能电表', water_meter: '智能水表' }
const query = ref({ deviceName: '', deviceType: '', onlineStatus: '' })
const list = ref([])
const houses = ref([])

const formOpen = ref(false)
const saving = ref(false)
const formRef = ref(null)
const form = ref({})

const formRules = {
  deviceCode: [
    { required: true, message: '请输入设备编码', trigger: 'blur' },
    { min: 2, max: 50, message: '设备编码长度需在 2 到 50 个字符之间', trigger: 'blur' }
  ],
  deviceName: [
    { required: true, message: '请输入设备名称', trigger: 'blur' },
    { min: 2, max: 100, message: '设备名称长度需在 2 到 100 个字符之间', trigger: 'blur' }
  ],
  deviceType: [{ required: true, message: '请选择设备类型', trigger: 'change' }],
  houseId: [{ required: true, message: '请选择关联房源', trigger: 'change' }],
  onlineStatus: [{ required: true, message: '请选择在线状态', trigger: 'change' }]
}

const reportOpen = ref(false)
const reporting = ref(false)
const reportFormRef = ref(null)
const reportForm = ref({})

const reportRules = {
  metricName: [{ required: true, message: '请输入指标名称', trigger: 'blur' }],
  metricValue: [{ required: true, type: 'number', message: '请输入有效的上报数值', trigger: 'change' }]
}

const load = async () => {
  const [devRes, houseRes] = await Promise.all([listDevices(query.value), listHouses({})])
  list.value = devRes.data || []
  houses.value = houseRes.data || []
}

const openForm = (row) => {
  form.value = row
    ? {
        deviceId: row.deviceId,
        deviceCode: row.deviceCode,
        deviceName: row.deviceName,
        deviceType: row.deviceType,
        houseId: row.houseId,
        locationDesc: row.locationDesc || '',
        batteryPct: row.batteryPct ?? 100,
        onlineStatus: row.onlineStatus || '1',
        lastValue: row.lastValue || '',
        remark: row.remark || ''
      }
    : {
        deviceCode: '',
        deviceName: '',
        deviceType: 'smart_lock',
        houseId: undefined,
        locationDesc: '',
        batteryPct: 100,
        onlineStatus: '1',
        lastValue: '',
        remark: ''
      }
  formOpen.value = true
  nextTick(() => formRef.value?.clearValidate())
}

const saveDevice = async () => {
  if (!formRef.value) return
  try {
    await formRef.value.validate()
  } catch {
    return
  }
  saving.value = true
  try {
    if (form.value.deviceId) {
      await updateDevice(form.value)
      ElMessage.success('智能设备更新成功')
    } else {
      await addDevice(form.value)
      ElMessage.success('智能设备新增成功')
    }
    formOpen.value = false
    await load()
  } finally {
    saving.value = false
  }
}

const doDel = async (row) => {
  try {
    await ElMessageBox.confirm(`确认删除设备「${row.deviceName}（${row.deviceCode}）」？关联的监测记录也会同步清理。`, '删除确认', {
      type: 'warning',
      confirmButtonText: '确认删除',
      cancelButtonText: '取消'
    })
  } catch {
    return
  }
  await delDevice(row.deviceId)
  ElMessage.success('设备删除成功')
  await load()
}

const openReport = (row) => {
  if (row.deviceType === 'smart_lock') reportForm.value = { deviceId: row.deviceId, metricName: '电量', metricValue: 11, unit: '%' }
  else if (row.deviceType === 'water_meter') reportForm.value = { deviceId: row.deviceId, metricName: '日用水量', metricValue: 3.6, unit: '吨' }
  else reportForm.value = { deviceId: row.deviceId, metricName: '日用电量', metricValue: 38.5, unit: 'kWh' }
  reportOpen.value = true
  nextTick(() => reportFormRef.value?.clearValidate())
}

const doReport = async () => {
  if (!reportFormRef.value) return
  try {
    await reportFormRef.value.validate()
  } catch {
    return
  }
  reporting.value = true
  try {
    const res = await reportDeviceData(reportForm.value)
    const isAlert = res.data?.isAlert === '1'
    ElMessage[isAlert ? 'warning' : 'success'](isAlert ? `已触发告警：${res.data.alertMsg}` : '数据上报正常')
    reportOpen.value = false
    await load()
  } finally {
    reporting.value = false
  }
}

onMounted(load)
</script>
