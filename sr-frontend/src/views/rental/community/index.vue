<template>
  <div class="app-container">
    <el-form :inline="true" :model="query" class="mb12">
      <el-form-item label="小区名称"><el-input v-model="query.name" placeholder="输入小区名称" clearable @keyup.enter="load" /></el-form-item>
      <el-form-item label="区域">
        <el-select v-model="query.district" placeholder="全部区域" clearable style="width: 140px">
          <el-option v-for="d in districts" :key="d" :label="d" :value="d" />
        </el-select>
      </el-form-item>
      <el-form-item>
        <el-button type="primary" color="#18181B" @click="load">查询</el-button>
        <el-button @click="openForm()">新增小区</el-button>
      </el-form-item>
    </el-form>

    <el-table :data="list" border stripe>
      <el-table-column prop="communityId" label="ID" width="60" />
      <el-table-column prop="name" label="小区名称" min-width="140" />
      <el-table-column prop="district" label="行政区" width="100" />
      <el-table-column prop="subwayLine" label="地铁交通" min-width="160" />
      <el-table-column prop="address" label="详细地址" min-width="200" />
      <el-table-column prop="propertyFee" label="物业费(元/㎡)" width="115" />
      <el-table-column prop="houseCount" label="房源数" width="80" />
      <el-table-column label="操作" width="140" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click="openForm(row)">编辑</el-button>
          <el-button link type="danger" @click="doDel(row.communityId)">删除</el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog v-model="open" :title="form.communityId ? '编辑小区' : '新增小区'" width="520px">
      <el-form ref="formRef" :model="form" :rules="formRules" label-width="92px">
        <el-form-item label="小区名称" prop="name">
          <el-input v-model="form.name" placeholder="例如：梧桐里花园公寓" />
        </el-form-item>
        <el-form-item label="行政区" prop="district">
          <el-select
            v-model="form.district"
            filterable
            allow-create
            default-first-option
            placeholder="请选择或输入行政区"
            style="width: 100%"
          >
            <el-option v-for="d in districts" :key="d" :label="d" :value="d" />
          </el-select>
        </el-form-item>
        <el-form-item label="地铁交通" prop="subwayLine">
          <el-input v-model="form.subwayLine" placeholder="例如：地铁2号线东风路站 320m" />
        </el-form-item>
        <el-form-item label="详细地址" prop="address">
          <el-input v-model="form.address" placeholder="请输入小区详细街道地址" />
        </el-form-item>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="建成年份" prop="buildYear">
              <el-input-number v-model="form.buildYear" :min="1980" :max="2035" style="width: 100%" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="物业费" prop="propertyFee">
              <el-input-number v-model="form.propertyFee" :precision="2" :min="0" :max="50" style="width: 100%" />
            </el-form-item>
          </el-col>
        </el-row>
        <el-form-item label="备注" prop="remark">
          <el-input v-model="form.remark" type="textarea" :rows="2" placeholder="可选填写社区配套说明" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="open = false">取消</el-button>
        <el-button type="primary" color="#18181B" :loading="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, nextTick, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { listCommunities, addCommunity, updateCommunity, delCommunity } from '@/api/rental'

const districts = ['滨河区', '云湖新区', '城西区', '高新区']
const query = ref({ name: '', district: '' })
const list = ref([])
const open = ref(false)
const saving = ref(false)
const formRef = ref(null)
const form = ref({})

const formRules = {
  name: [
    { required: true, message: '请输入小区名称', trigger: 'blur' },
    { min: 2, max: 100, message: '小区名称长度需在 2 到 100 个字符之间', trigger: 'blur' }
  ],
  district: [{ required: true, message: '请选择或输入所属行政区', trigger: 'change' }],
  address: [
    { required: true, message: '请输入详细地址', trigger: 'blur' },
    { min: 4, max: 255, message: '详细地址长度需在 4 到 255 个字符之间', trigger: 'blur' }
  ]
}

const load = async () => {
  list.value = (await listCommunities(query.value)).data || []
}

const openForm = (row) => {
  form.value = row
    ? {
        ...row,
        propertyFee: row.propertyFee != null ? Number(row.propertyFee) : 0
      }
    : {
        name: '',
        district: '',
        subwayLine: '',
        address: '',
        buildYear: 2022,
        propertyFee: 2.5,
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
    if (form.value.communityId) await updateCommunity(form.value)
    else await addCommunity(form.value)
    ElMessage.success('保存成功')
    open.value = false
    await load()
  } finally {
    saving.value = false
  }
}

const doDel = async (id) => {
  try {
    await ElMessageBox.confirm('确认删除该小区？若小区下存在房源需先清理房源。', '提示', { type: 'warning' })
  } catch {
    return
  }
  await delCommunity(id)
  ElMessage.success('删除成功')
  await load()
}

onMounted(load)
</script>
