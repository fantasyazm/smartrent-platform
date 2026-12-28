<template>
  <div class="app-container">
    <el-form :inline="true" :model="query" class="mb12">
      <el-form-item label="规则名称">
        <el-input v-model="query.ruleName" placeholder="输入规则名称" clearable style="width: 180px" @keyup.enter="load" />
      </el-form-item>
      <el-form-item label="设备类型">
        <el-select v-model="query.deviceType" placeholder="全部类型" clearable style="width: 140px">
          <el-option label="智能门锁" value="smart_lock" />
          <el-option label="智能电表" value="electric_meter" />
          <el-option label="智能水表" value="water_meter" />
        </el-select>
      </el-form-item>
      <el-form-item label="启用状态">
        <el-select v-model="query.enabled" placeholder="全部状态" clearable style="width: 120px">
          <el-option label="已启用" value="1" />
          <el-option label="已停用" value="0" />
        </el-select>
      </el-form-item>
      <el-form-item>
        <el-button type="primary" color="#18181B" @click="load">查询</el-button>
        <el-button @click="openForm()">新增规则</el-button>
      </el-form-item>
    </el-form>

    <el-table :data="list" border stripe>
      <el-table-column prop="ruleName" label="规则名称" min-width="170" />
      <el-table-column label="设备类型" width="120">
        <template #default="{ row }">{{ typeMap[row.deviceType] || row.deviceType }}</template>
      </el-table-column>
      <el-table-column prop="metricName" label="指标" width="110" />
      <el-table-column label="触发条件" width="130">
        <template #default="{ row }">{{ row.compareOp }} {{ row.thresholdVal }} {{ row.unit }}</template>
      </el-table-column>
      <el-table-column label="级别" width="90">
        <template #default="{ row }">
          <el-tag :type="severityTag(row.severity)">{{ row.severity || '一般' }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="启用" width="85">
        <template #default="{ row }">
          <el-switch v-model="row.enabled" active-value="1" inactive-value="0" @change="toggle(row)" />
        </template>
      </el-table-column>
      <el-table-column prop="description" label="说明" min-width="220" />
      <el-table-column label="操作" width="140" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click="openForm(row)">编辑</el-button>
          <el-button link type="danger" @click="doDel(row)">删除</el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog v-model="formOpen" :title="form.ruleId ? '编辑告警规则' : '新增告警规则'" width="540px">
      <el-form ref="formRef" :model="form" :rules="formRules" label-width="92px">
        <el-form-item label="规则名称" prop="ruleName">
          <el-input v-model="form.ruleName" placeholder="例如：智能门锁低电量告警" />
        </el-form-item>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="设备类型" prop="deviceType">
              <el-select v-model="form.deviceType" placeholder="请选择设备类型" style="width: 100%">
                <el-option label="智能门锁" value="smart_lock" />
                <el-option label="智能电表" value="electric_meter" />
                <el-option label="智能水表" value="water_meter" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="监测指标" prop="metricName">
              <el-select
                v-model="form.metricName"
                filterable
                allow-create
                default-first-option
                placeholder="选择或输入指标"
                style="width: 100%"
                @change="handleMetricChange"
              >
                <el-option v-for="m in metricPresets" :key="m.name" :label="m.name" :value="m.name" />
              </el-select>
            </el-form-item>
          </el-col>
        </el-row>
        <el-row :gutter="12">
          <el-col :span="8">
            <el-form-item label="比较符号" prop="compareOp">
              <el-select v-model="form.compareOp" style="width: 100%">
                <el-option label="小于 (<)" value="<" />
                <el-option label="小于等于 (<=)" value="<=" />
                <el-option label="大于 (>)" value=">" />
                <el-option label="大于等于 (>=)" value=">=" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="8">
            <el-form-item label="阈值" prop="thresholdVal" label-width="62px">
              <el-input-number v-model="form.thresholdVal" :precision="2" :controls="false" style="width: 100%" />
            </el-form-item>
          </el-col>
          <el-col :span="8">
            <el-form-item label="单位" prop="unit" label-width="56px">
              <el-input v-model="form.unit" placeholder="%/kWh/吨" />
            </el-form-item>
          </el-col>
        </el-row>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="告警级别" prop="severity">
              <el-select v-model="form.severity" style="width: 100%">
                <el-option label="严重" value="严重" />
                <el-option label="重要" value="重要" />
                <el-option label="一般" value="一般" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="立即启用" prop="enabled">
              <el-switch v-model="form.enabled" active-value="1" inactive-value="0" />
            </el-form-item>
          </el-col>
        </el-row>
        <el-form-item label="规则说明" prop="description">
          <el-input v-model="form.description" type="textarea" :rows="2" placeholder="说明触发该告警时的建议处理措施" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="formOpen = false">取消</el-button>
        <el-button type="primary" color="#18181B" :loading="saving" @click="saveRule">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, nextTick, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { listAlertRules, addAlertRule, updateAlertRule, delAlertRule } from '@/api/rental'

const typeMap = { smart_lock: '智能门锁', electric_meter: '智能电表', water_meter: '智能水表' }
const metricPresets = [
  { name: '电量', unit: '%' },
  { name: '日用电量', unit: 'kWh' },
  { name: '瞬时功率', unit: 'kW' },
  { name: '日用水量', unit: '吨' },
  { name: '离线时长', unit: '分钟' }
]

const query = ref({ ruleName: '', deviceType: '', enabled: '' })
const list = ref([])
const formOpen = ref(false)
const saving = ref(false)
const formRef = ref(null)
const form = ref({})

const formRules = {
  ruleName: [
    { required: true, message: '请输入告警规则名称', trigger: 'blur' },
    { min: 2, max: 100, message: '规则名称长度需在 2 到 100 个字符之间', trigger: 'blur' }
  ],
  deviceType: [{ required: true, message: '请选择设备类型', trigger: 'change' }],
  metricName: [{ required: true, message: '请选择或输入监测指标', trigger: 'change' }],
  compareOp: [{ required: true, message: '请选择比较符号', trigger: 'change' }],
  thresholdVal: [{ required: true, type: 'number', message: '请输入有效的阈值数值', trigger: 'change' }],
  severity: [{ required: true, message: '请选择告警级别', trigger: 'change' }]
}

const severityTag = (s) => ({ '严重': 'danger', '重要': 'warning', '一般': 'info' }[s] || 'info')

const load = async () => {
  list.value = (await listAlertRules(query.value)).data || []
}

const toggle = async (row) => {
  try {
    await updateAlertRule({ ruleId: row.ruleId, enabled: row.enabled })
    ElMessage.success(row.enabled === '1' ? '规则已启用' : '规则已停用')
  } catch {
    row.enabled = row.enabled === '1' ? '0' : '1'
  }
}

const handleMetricChange = (val) => {
  const matched = metricPresets.find(m => m.name === val)
  if (matched && !form.value.unit) {
    form.value.unit = matched.unit
  }
}

const openForm = (row) => {
  form.value = row
    ? {
        ruleId: row.ruleId,
        ruleName: row.ruleName,
        deviceType: row.deviceType,
        metricName: row.metricName,
        compareOp: row.compareOp,
        thresholdVal: Number(row.thresholdVal),
        unit: row.unit || '',
        severity: row.severity || '重要',
        enabled: row.enabled || '1',
        description: row.description || ''
      }
    : {
        ruleName: '',
        deviceType: 'smart_lock',
        metricName: '电量',
        compareOp: '<',
        thresholdVal: 20,
        unit: '%',
        severity: '重要',
        enabled: '1',
        description: ''
      }
  formOpen.value = true
  nextTick(() => formRef.value?.clearValidate())
}

const saveRule = async () => {
  if (!formRef.value) return
  try {
    await formRef.value.validate()
  } catch {
    return
  }
  saving.value = true
  try {
    if (form.value.ruleId) {
      await updateAlertRule(form.value)
      ElMessage.success('告警规则更新成功')
    } else {
      await addAlertRule(form.value)
      ElMessage.success('告警规则新增成功')
    }
    formOpen.value = false
    await load()
  } finally {
    saving.value = false
  }
}

const doDel = async (row) => {
  try {
    await ElMessageBox.confirm(`确认删除告警规则「${row.ruleName}」？`, '删除确认', {
      type: 'warning',
      confirmButtonText: '确认删除',
      cancelButtonText: '取消'
    })
  } catch {
    return
  }
  await delAlertRule(row.ruleId)
  ElMessage.success('告警规则删除成功')
  await load()
}

onMounted(load)
</script>
