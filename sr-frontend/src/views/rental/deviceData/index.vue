<template>
  <div class="app-container">
    <el-form :inline="true" :model="query" class="mb12">
      <el-form-item label="是否告警">
        <el-select v-model="query.isAlert" clearable style="width: 120px">
          <el-option label="仅看告警" value="1" />
          <el-option label="正常数据" value="0" />
        </el-select>
      </el-form-item>
      <el-form-item label="处理状态">
        <el-select v-model="query.handleStatus" clearable style="width: 120px">
          <el-option label="待处理" value="1" />
          <el-option label="已处理" value="2" />
        </el-select>
      </el-form-item>
      <el-form-item><el-button type="primary" color="#18181B" @click="load">查询</el-button></el-form-item>
    </el-form>

    <el-table :data="list" border stripe>
      <el-table-column prop="deviceName" label="设备名称" min-width="170" />
      <el-table-column prop="metricName" label="指标" width="90" />
      <el-table-column label="读数" width="100">
        <template #default="{ row }">{{ row.metricValue }} {{ row.unit }}</template>
      </el-table-column>
      <el-table-column label="告警级别" width="90">
        <template #default="{ row }">
          <el-tag v-if="row.isAlert === '1'" :type="row.alertLevel === '严重' ? 'danger' : 'warning'">{{ row.alertLevel }}</el-tag>
          <el-tag v-else type="success">正常</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="alertMsg" label="告警说明" min-width="230" />
      <el-table-column label="状态" width="85">
        <template #default="{ row }">{{ { '0': '无需处理', '1': '待处理', '2': '已处理' }[row.handleStatus] }}</template>
      </el-table-column>
      <el-table-column prop="reportTime" label="上报时间" width="160" />
      <el-table-column label="操作" width="110">
        <template #default="{ row }">
          <el-button v-if="row.isAlert === '1' && row.handleStatus === '1'" link type="primary" @click="doHandle(row.dataId)">标记处理</el-button>
        </template>
      </el-table-column>
    </el-table>
  </div>
</template>

<script setup>
import { ref, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { listDeviceData, handleDeviceAlert } from '@/api/rental'

const query = ref({ isAlert: '', handleStatus: '' })
const list = ref([])
const load = async () => { list.value = (await listDeviceData(query.value)).data || [] }
const doHandle = async (id) => {
  const { value } = await ElMessageBox.prompt('填写核查处理备注', '处理设备告警', { inputValue: '已安排运维现场核查并排除异常' })
  await handleDeviceAlert(id, value)
  ElMessage.success('告警已标记处理')
  load()
}
onMounted(load)
</script>
