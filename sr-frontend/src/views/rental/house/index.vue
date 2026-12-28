<template>
  <div class="app-container">
    <el-form :inline="true" :model="query" class="mb12">
      <el-form-item label="关键词"><el-input v-model="query.keyword" placeholder="标题/小区/标签" clearable @keyup.enter="load" /></el-form-item>
      <el-form-item label="房态">
        <el-select v-model="query.status" placeholder="全部房态" clearable style="width: 130px">
          <el-option label="待审核" value="0" />
          <el-option label="空置上架" value="1" />
          <el-option label="预约中" value="2" />
          <el-option label="已出租" value="3" />
          <el-option label="维护中" value="4" />
        </el-select>
      </el-form-item>
      <el-form-item>
        <el-button type="primary" color="#18181B" @click="load">查询</el-button>
        <el-button @click="openForm()">新增房源</el-button>
      </el-form-item>
    </el-form>

    <el-table :data="list" border stripe>
      <el-table-column label="封面" width="90">
        <template #default="{ row }">
          <img :src="row.coverUrl || '/images/smartrent/sr_room_01.png'" style="width: 64px; height: 42px; object-fit: cover; border-radius: 6px" />
        </template>
      </el-table-column>
      <el-table-column prop="title" label="房源标题" min-width="210" />
      <el-table-column prop="communityName" label="小区" width="120" />
      <el-table-column prop="layout" label="户型" width="110" />
      <el-table-column prop="area" label="面积(㎡)" width="85" />
      <el-table-column prop="rentPrice" label="月租(元)" width="90" />
      <el-table-column prop="rentType" label="方式" width="65" />
      <el-table-column label="房态" width="100">
        <template #default="{ row }">
          <el-tag :type="statusTag(row.status)">{{ statusText(row.status) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="viewCount" label="浏览" width="65" />
      <el-table-column label="操作" width="150" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click="openForm(row)">编辑</el-button>
          <el-button link type="danger" @click="doDel(row.houseId)">删除</el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog v-model="open" :title="form.houseId ? '编辑房源（保存自动淘汰 Redis 缓存）' : '新增房源'" width="600px">
      <el-form ref="formRef" :model="form" :rules="formRules" label-width="92px">
        <el-form-item label="房源标题" prop="title">
          <el-input v-model="form.title" placeholder="例如：梧桐里·南向精装一居 近地铁2号线" />
        </el-form-item>
        <el-form-item label="所属小区" prop="communityId">
          <el-select v-model="form.communityId" filterable placeholder="请选择所属小区" style="width: 100%">
            <el-option v-for="c in communities" :key="c.communityId" :label="`${c.name}（${c.district}）`" :value="c.communityId" />
          </el-select>
        </el-form-item>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="楼栋" prop="buildingNo">
              <el-input v-model="form.buildingNo" placeholder="例如：3号楼" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="房号" prop="roomNo">
              <el-input v-model="form.roomNo" placeholder="例如：1205" />
            </el-form-item>
          </el-col>
        </el-row>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="户型" prop="layout">
              <el-input v-model="form.layout" placeholder="例如：1室1厅1卫" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="面积(㎡)" prop="area">
              <el-input-number v-model="form.area" :min="8" :max="500" :precision="1" style="width: 100%" />
            </el-form-item>
          </el-col>
        </el-row>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="月租(元)" prop="rentPrice">
              <el-input-number v-model="form.rentPrice" :min="300" :max="99999" style="width: 100%" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="租赁方式" prop="rentType">
              <el-select v-model="form.rentType" style="width: 100%">
                <el-option label="整租" value="整租" />
                <el-option label="合租" value="合租" />
              </el-select>
            </el-form-item>
          </el-col>
        </el-row>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="楼层" prop="floorInfo">
              <el-input v-model="form.floorInfo" placeholder="例如：12/26层" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="朝向" prop="orientation">
              <el-input v-model="form.orientation" placeholder="例如：朝南 / 南北通透" />
            </el-form-item>
          </el-col>
        </el-row>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="房态" prop="status">
              <el-select v-model="form.status" style="width: 100%">
                <el-option label="待审核" value="0" />
                <el-option label="空置上架" value="1" />
                <el-option label="预约中" value="2" />
                <el-option label="已出租" value="3" />
                <el-option label="维护中" value="4" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="封面图" prop="coverUrl">
              <el-select v-model="form.coverUrl" style="width: 100%">
                <el-option v-for="i in 7" :key="i" :label="`实景房源图 0${i}`" :value="`/images/smartrent/sr_room_0${i}.png`" />
              </el-select>
            </el-form-item>
          </el-col>
        </el-row>
        <el-form-item label="标签(逗号)" prop="tags">
          <el-input v-model="form.tags" placeholder="例如：近地铁,精装修,智能门锁" />
        </el-form-item>
        <el-form-item label="热门精选" prop="isHot">
          <el-switch v-model="form.isHot" active-value="1" inactive-value="0" />
        </el-form-item>
        <el-form-item label="描述" prop="description">
          <el-input v-model="form.description" type="textarea" :rows="2" placeholder="介绍采光、装修与周边配套" />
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
import { listHouses, addHouse, updateHouse, delHouse, listCommunities } from '@/api/rental'

const query = ref({ keyword: '', status: '' })
const list = ref([])
const communities = ref([])
const open = ref(false)
const saving = ref(false)
const formRef = ref(null)
const form = ref({})

const formRules = {
  title: [
    { required: true, message: '请输入房源标题', trigger: 'blur' },
    { min: 4, max: 120, message: '房源标题长度需在 4 到 120 个字符之间', trigger: 'blur' }
  ],
  communityId: [{ required: true, message: '请选择所属小区', trigger: 'change' }],
  buildingNo: [{ required: true, message: '请输入楼栋号', trigger: 'blur' }],
  roomNo: [{ required: true, message: '请输入房号', trigger: 'blur' }],
  layout: [{ required: true, message: '请输入户型（如 1室1厅1卫）', trigger: 'blur' }],
  area: [{ required: true, type: 'number', message: '请输入有效的建筑面积', trigger: 'change' }],
  rentPrice: [{ required: true, type: 'number', message: '请输入有效的月租金额', trigger: 'change' }],
  rentType: [{ required: true, message: '请选择租赁方式', trigger: 'change' }],
  status: [{ required: true, message: '请选择房态', trigger: 'change' }]
}

const statusText = (s) => ({ '0': '待审核', '1': '空置上架', '2': '预约中', '3': '已出租', '4': '维护中' }[s] || s)
const statusTag = (s) => ({ '0': 'info', '1': 'success', '2': 'warning', '3': '', '4': 'danger' }[s] || '')

const load = async () => {
  const [hRes, cRes] = await Promise.all([listHouses(query.value), listCommunities({})])
  list.value = hRes.data || []
  communities.value = cRes.data || []
}

const openForm = (row) => {
  form.value = row
    ? {
        ...row,
        area: row.area != null ? Number(row.area) : undefined,
        rentPrice: row.rentPrice != null ? Number(row.rentPrice) : undefined
      }
    : {
        title: '',
        communityId: undefined,
        buildingNo: '',
        roomNo: '',
        layout: '1室1厅1卫',
        area: 48,
        rentPrice: 2400,
        rentType: '整租',
        floorInfo: '',
        orientation: '朝南',
        status: '1',
        isHot: '0',
        coverUrl: '/images/smartrent/sr_room_01.png',
        tags: '',
        description: ''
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
    if (form.value.houseId) await updateHouse(form.value)
    else await addHouse(form.value)
    ElMessage.success('保存成功（已同步淘汰 Redis 房源缓存）')
    open.value = false
    await load()
  } finally {
    saving.value = false
  }
}

const doDel = async (id) => {
  try {
    await ElMessageBox.confirm('确认删除该房源？', '提示', { type: 'warning' })
  } catch {
    return
  }
  await delHouse(id)
  ElMessage.success('删除成功')
  await load()
}

onMounted(load)
</script>
