<template>
  <div class="app-container">
    <el-form :inline="true" :model="query" class="mb12">
      <el-form-item label="租客姓名"><el-input v-model="query.tenantName" clearable /></el-form-item>
      <el-form-item label="状态">
        <el-select v-model="query.status" clearable style="width: 130px">
          <el-option label="待审批" value="0" />
          <el-option label="已确认" value="1" />
          <el-option label="已完成" value="2" />
          <el-option label="已驳回" value="3" />
          <el-option label="已取消" value="4" />
        </el-select>
      </el-form-item>
      <el-form-item><el-button type="primary" color="#18181B" @click="load">查询</el-button></el-form-item>
    </el-form>

    <el-table :data="list" border stripe>
      <el-table-column prop="bookingNo" label="预约编号" width="150" />
      <el-table-column prop="houseTitle" label="房源" min-width="190" />
      <el-table-column prop="tenantName" label="租客" width="100" />
      <el-table-column prop="tenantPhone" label="电话" width="120" />
      <el-table-column prop="visitDate" label="日期" width="110" />
      <el-table-column prop="timeSlot" label="时段" width="115" />
      <el-table-column label="状态" width="90">
        <template #default="{ row }"><el-tag :type="tag(row.status)">{{ text(row.status) }}</el-tag></template>
      </el-table-column>
      <el-table-column prop="auditRemark" label="审核意见" min-width="140" />
      <el-table-column label="审批操作" width="210">
        <template #default="{ row }">
          <el-button v-if="row.status === '0'" link type="success" @click="doAudit(row.bookingId, 'approve')">通过</el-button>
          <el-button v-if="row.status === '0'" link type="danger" @click="doAudit(row.bookingId, 'reject')">驳回</el-button>
          <el-button v-if="row.status === '1'" link type="primary" @click="doAudit(row.bookingId, 'complete')">完成看房</el-button>
        </template>
      </el-table-column>
    </el-table>
  </div>
</template>

<script setup>
import { ref, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { listBookings, auditBooking } from '@/api/rental'

const query = ref({ tenantName: '', status: '' })
const list = ref([])
const text = (s) => ({ '0': '待审批', '1': '已确认', '2': '已完成', '3': '已驳回', '4': '已取消' }[s] || s)
const tag = (s) => ({ '0': 'warning', '1': 'success', '2': 'info', '3': 'danger', '4': 'info' }[s] || '')

const load = async () => { list.value = (await listBookings(query.value)).data || [] }
const doAudit = async (id, action) => {
  const { value } = await ElMessageBox.prompt('请填写审核备注（可选）', action === 'approve' ? '审核通过' : action === 'reject' ? '驳回并释放 Redis 时段锁' : '标记看房完成', { inputValue: '' })
  await auditBooking(id, { action, opinion: value || '' })
  ElMessage.success('操作成功')
  load()
}
onMounted(load)
</script>
