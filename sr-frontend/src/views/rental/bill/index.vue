<template>
  <div class="app-container">
    <el-form :inline="true" :model="query" class="mb12">
      <el-form-item label="租客"><el-input v-model="query.tenantName" clearable /></el-form-item>
      <el-form-item label="状态">
        <el-select v-model="query.status" clearable style="width: 120px">
          <el-option label="待支付" value="0" />
          <el-option label="已支付" value="1" />
          <el-option label="已逾期" value="2" />
        </el-select>
      </el-form-item>
      <el-form-item><el-button type="primary" color="#18181B" @click="load">查询</el-button></el-form-item>
    </el-form>

    <el-table :data="list" border stripe>
      <el-table-column prop="billNo" label="账单编号" width="140" />
      <el-table-column prop="houseTitle" label="房源" min-width="190" />
      <el-table-column prop="tenantName" label="租客" width="90" />
      <el-table-column prop="billType" label="类型" width="75" />
      <el-table-column prop="billPeriod" label="账期" width="115" />
      <el-table-column prop="amount" label="金额(元)" width="95" />
      <el-table-column prop="dueDate" label="应缴日" width="105" />
      <el-table-column label="状态" width="85">
        <template #default="{ row }">
          <el-tag :type="row.status === '1' ? 'success' : row.status === '2' ? 'danger' : 'warning'">
            {{ { '0': '待支付', '1': '已支付', '2': '已逾期', '3': '已作废' }[row.status] }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="payMethod" label="支付方式" width="110" />
      <el-table-column label="操作" width="110">
        <template #default="{ row }">
          <el-button v-if="row.status !== '1'" link type="success" @click="doPay(row.billId)">核销已付</el-button>
        </template>
      </el-table-column>
    </el-table>
  </div>
</template>

<script setup>
import { ref, onMounted } from 'vue'
import { ElMessage } from 'element-plus'
import { listBills, payBill } from '@/api/rental'

const query = ref({ tenantName: '', status: '' })
const list = ref([])
const load = async () => { list.value = (await listBills(query.value)).data || [] }
const doPay = async (id) => {
  await payBill(id, '后台人工核销')
  ElMessage.success('账单已核销')
  load()
}
onMounted(load)
</script>
