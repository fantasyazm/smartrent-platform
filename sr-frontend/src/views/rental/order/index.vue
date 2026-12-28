<template>
  <div class="app-container">
    <el-form :inline="true" :model="query" class="mb12">
      <el-form-item label="状态">
        <el-select v-model="query.status" clearable style="width: 120px">
          <el-option label="待接单" value="0" />
          <el-option label="处理中" value="1" />
          <el-option label="已完成" value="2" />
        </el-select>
      </el-form-item>
      <el-form-item><el-button type="primary" color="#18181B" @click="load">查询</el-button></el-form-item>
    </el-form>

    <el-table :data="list" border stripe>
      <el-table-column prop="orderNo" label="工单号" width="145" />
      <el-table-column prop="houseTitle" label="房源" min-width="180" />
      <el-table-column prop="tenantName" label="租客" width="85" />
      <el-table-column prop="serviceType" label="类型" width="95" />
      <el-table-column prop="urgency" label="紧急度" width="75" />
      <el-table-column prop="description" label="问题描述" min-width="200" />
      <el-table-column prop="assigneeName" label="处理人" width="90" />
      <el-table-column label="状态" width="85">
        <template #default="{ row }">
          <el-tag :type="row.status === '2' ? 'success' : row.status === '1' ? 'warning' : 'danger'">
            {{ { '0': '待接单', '1': '处理中', '2': '已完成', '3': '已取消' }[row.status] }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="160">
        <template #default="{ row }">
          <el-button v-if="row.status === '0'" link type="primary" @click="dispatch(row)">派单接单</el-button>
          <el-button v-if="row.status === '1'" link type="success" @click="finish(row)">标记完成</el-button>
        </template>
      </el-table-column>
    </el-table>
  </div>
</template>

<script setup>
import { ref, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { listOrders, updateOrder } from '@/api/rental'

const query = ref({ status: '' })
const list = ref([])
const load = async () => { list.value = (await listOrders(query.value)).data || [] }
const dispatch = async (row) => {
  const { value } = await ElMessageBox.prompt('输入指派师傅姓名', '派单', { inputValue: '王师傅' })
  await updateOrder({ orderId: row.orderId, assigneeName: value, status: '1' })
  ElMessage.success('已派单')
  load()
}
const finish = async (row) => {
  const { value } = await ElMessageBox.prompt('填写处理结果备注', '完成工单', { inputValue: '已修复并验收正常' })
  await updateOrder({ orderId: row.orderId, handleResult: value, status: '2' })
  ElMessage.success('工单已完成')
  load()
}
onMounted(load)
</script>
