<template>
  <div class="app-container">
    <el-table :data="list" border stripe>
      <el-table-column prop="recordId" label="ID" width="65" />
      <el-table-column prop="targetType" label="业务类型" width="100" />
      <el-table-column prop="targetId" label="单据ID" width="80" />
      <el-table-column prop="action" label="动作" width="100" />
      <el-table-column prop="auditorName" label="操作人" width="120" />
      <el-table-column prop="opinion" label="审批意见" min-width="240" />
      <el-table-column prop="createTime" label="时间" width="170" />
    </el-table>
  </div>
</template>

<script setup>
import { ref, onMounted } from 'vue'
import { listAudits } from '@/api/rental'
const list = ref([])
onMounted(async () => { list.value = (await listAudits({})).data || [] })
</script>
