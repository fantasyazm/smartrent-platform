<template>
  <div class="app-container sr-dashboard">
    <!-- 顶部 KPI -->
    <el-row :gutter="16" class="kpi-row">
      <el-col :xs="12" :sm="6" v-for="card in kpiCards" :key="card.label">
        <div class="kpi-card">
          <div class="kpi-label">{{ card.label }}</div>
          <div class="kpi-value" :style="{ color: card.color }">{{ card.value }}</div>
          <div class="kpi-sub">{{ card.sub }}</div>
        </div>
      </el-col>
    </el-row>

    <!-- 4 个 ECharts 图表 -->
    <el-row :gutter="14" style="margin-top: 12px">
      <el-col :xs="24" :md="12">
        <el-card shadow="never" class="chart-card">
          <template #header><span>房源状态分布</span></template>
          <div ref="housePieRef" class="chart-box" />
        </el-card>
      </el-col>
      <el-col :xs="24" :md="12">
        <el-card shadow="never" class="chart-card">
          <template #header><span>各区域房源数量与均价</span></template>
          <div ref="districtBarRef" class="chart-box" />
        </el-card>
      </el-col>
    </el-row>

    <el-row :gutter="14" style="margin-top: 12px">
      <el-col :xs="24" :md="12">
        <el-card shadow="never" class="chart-card">
          <template #header><span>账单金额状态汇总（元）</span></template>
          <div ref="billBarRef" class="chart-box" />
        </el-card>
      </el-col>
      <el-col :xs="24" :md="12">
        <el-card shadow="never" class="chart-card">
          <template #header><span>报修/保洁工单类型分布</span></template>
          <div ref="orderPieRef" class="chart-box" />
        </el-card>
      </el-col>
    </el-row>

    <!-- Redis 实时监控面板 -->
    <el-card shadow="never" style="margin-top: 12px" class="chart-card">
      <template #header>
        <div class="redis-header">
          <span>Redis 业务缓存与防冲突锁实时监控（DB {{ redisInfo.database ?? 1 }}）</span>
          <div class="redis-actions">
            <el-tag :type="stats.fromCache ? 'success' : 'warning'" effect="plain">
              本次看板来源：{{ stats.fromCache ? 'Redis 缓存命中' : 'PostgreSQL 实时计算并回填' }}
            </el-tag>
            <el-tag type="info" effect="plain">命中 {{ redisInfo.cacheHits ?? 0 }} / 未命中 {{ redisInfo.cacheMisses ?? 0 }}</el-tag>
            <el-button size="small" @click="loadAll">刷新</el-button>
            <el-button size="small" type="danger" plain @click="handleFlush">主动淘汰缓存</el-button>
            <el-button size="small" type="primary" color="#18181B" @click="openPortal">打开租客门户</el-button>
          </div>
        </div>
      </template>
      <el-table :data="redisInfo.activeKeys || []" size="small" stripe empty-text="当前无 sr:* 活跃业务键（点击刷新门户或预约后自动出现）">
        <el-table-column prop="key" label="Redis Key" min-width="260" />
        <el-table-column prop="category" label="用途分类" width="140">
          <template #default="{ row }">
            <el-tag :type="row.category === '预约防冲突锁' ? 'danger' : row.category === '看板统计缓存' ? 'warning' : 'success'" size="small">
              {{ row.category }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="ttlSeconds" label="剩余 TTL（秒）" width="140" />
      </el-table>
    </el-card>
  </div>
</template>

<script setup>
import { ref, computed, onMounted, onBeforeUnmount, nextTick } from 'vue'
import echarts from '@/utils/echarts'
import { ElMessage } from 'element-plus'
import { getDashboardStats, getRedisSummary, flushBusinessCache } from '@/api/rental'

const stats = ref({ overview: {}, fromCache: false })
const redisInfo = ref({})

const housePieRef = ref(null)
const districtBarRef = ref(null)
const billBarRef = ref(null)
const orderPieRef = ref(null)
let charts = []

const kpiCards = computed(() => {
  const o = stats.value.overview || {}
  const total = Number(o.totalHouses || 0)
  const rented = Number(o.rentedHouses || 0)
  const rate = total > 0 ? ((rented * 100) / total).toFixed(1) + '%' : '0%'
  return [
    { label: '房源总数 / 出租率', value: `${total} 套`, sub: `已出租 ${rented} · 出租率 ${rate}`, color: '#18181B' },
    { label: '待审批看房预约', value: `${o.pendingBookings || 0} 单`, sub: `在租合同 ${o.activeContracts || 0} 份`, color: '#B85D43' },
    { label: '未处理设备告警', value: `${o.pendingAlerts || 0} 条`, sub: `在线设备 ${o.onlineDevices || 0}/${o.totalDevices || 0}`, color: '#C93B3B' },
    { label: '累计实收账单', value: `¥${o.paidAmount || 0}`, sub: `待收/逾期 ¥${o.unpaidAmount || 0}`, color: '#2E7D5B' }
  ]
})

const renderCharts = () => {
  charts.forEach(c => c.dispose())
  charts = []
  const palette = ['#18181B', '#B85D43', '#2E7D5B', '#B87323', '#3B5B8A', '#8B8982']

  const makeChart = (el, option) => {
    if (!el) return
    const c = echarts.init(el)
    c.setOption(option)
    charts.push(c)
  }

  makeChart(housePieRef.value, {
    color: palette,
    tooltip: { trigger: 'item' },
    legend: { orient: 'vertical', right: 8, top: 'middle', itemWidth: 12, itemHeight: 10, textStyle: { fontSize: 12 } },
    series: [{
      type: 'pie', radius: ['38%', '64%'], center: ['36%', '50%'],
      data: stats.value.houseStatus || [],
      label: { formatter: '{b}: {c}套', fontSize: 12 }
    }]
  })

  const ds = stats.value.districtStats || []
  makeChart(districtBarRef.value, {
    color: ['#18181B', '#B85D43'],
    tooltip: { trigger: 'axis' },
    legend: { top: 0, itemWidth: 14, itemHeight: 10 },
    grid: { top: 32, bottom: 22, left: 42, right: 48 },
    xAxis: { type: 'category', data: ds.map(i => i.name) },
    yAxis: [
      { type: 'value', name: '套数', nameGap: 8 },
      { type: 'value', name: '均价(元)', nameGap: 8 }
    ],
    series: [
      { name: '房源数', type: 'bar', data: ds.map(i => i.value), barWidth: 26 },
      { name: '平均月租', type: 'line', yAxisIndex: 1, data: ds.map(i => i.avgPrice) }
    ]
  })

  const bs = stats.value.billStatus || []
  makeChart(billBarRef.value, {
    color: ['#2E7D5B'],
    tooltip: { trigger: 'axis' },
    grid: { top: 30, bottom: 22, left: 56, right: 20 },
    xAxis: { type: 'category', data: bs.map(i => i.name) },
    yAxis: { type: 'value', name: '金额(元)', nameGap: 8 },
    series: [{ name: '账单总额', type: 'bar', data: bs.map(i => i.value), barWidth: 34 }]
  })

  makeChart(orderPieRef.value, {
    color: palette,
    tooltip: { trigger: 'item' },
    legend: { orient: 'vertical', right: 12, top: 'middle', itemWidth: 12, itemHeight: 10, textStyle: { fontSize: 12 } },
    series: [{
      type: 'pie', radius: '62%', center: ['36%', '50%'],
      data: stats.value.orderTypes || [],
      label: { fontSize: 12 }
    }]
  })
}

const loadAll = async () => {
  try {
    const [sRes, rRes] = await Promise.all([getDashboardStats(), getRedisSummary()])
    stats.value = sRes.data || {}
    redisInfo.value = rRes.data || {}
    nextTick(renderCharts)
  } catch {
    // 无看板权限或接口异常时静默兜底，避免未捕获 Promise 拒绝
  }
}

const handleFlush = async () => {
  await flushBusinessCache()
  ElMessage.success('已淘汰房源与看板 Redis 缓存，下次访问将回源 PostgreSQL 并重新回填')
  loadAll()
}

const openPortal = () => window.open('/portal', '_blank')

const onResize = () => charts.forEach(c => c.resize())

onMounted(() => {
  loadAll()
  window.addEventListener('resize', onResize)
})
onBeforeUnmount(() => {
  window.removeEventListener('resize', onResize)
  charts.forEach(c => c.dispose())
})
</script>

<style scoped>
.sr-dashboard { background: #FAF9F6; min-height: calc(100vh - 84px); padding: 12px 16px; }
.kpi-card {
  background: #FFFFFF; border: 1px solid #E8E5DF; border-radius: 12px; padding: 12px 16px;
}
.kpi-label { font-size: 12px; color: #8B8982; }
.kpi-value { font-size: 22px; font-weight: 700; margin: 4px 0; }
.kpi-sub { font-size: 12px; color: #52525B; }
.chart-card { border-radius: 12px; border-color: #E8E5DF; }
.chart-card :deep(.el-card__header) { padding: 10px 16px; font-size: 14px; font-weight: 600; }
.chart-card :deep(.el-card__body) { padding: 10px 14px; }
.chart-box { height: 158px; width: 100%; }
.redis-header { display: flex; justify-content: space-between; align-items: center; flex-wrap: wrap; gap: 8px; }
.redis-actions { display: flex; gap: 8px; align-items: center; flex-wrap: wrap; }
</style>
