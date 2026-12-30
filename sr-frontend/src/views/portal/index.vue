<template>
  <div class="sr-portal">
    <!-- 顶部毛玻璃导航 -->
    <PortalHeader subtitle="智慧租房" @logged-out="handleLoggedOut">
      <template #links>
        <button class="sr-btn-ghost" @click="scrollToHouses">精选房源</button>
        <button class="sr-btn-ghost" @click="router.push('/portal/my')">我的空间</button>
        <button class="sr-btn-ghost" @click="aiOpen = true">AI 找房助手</button>
      </template>
    </PortalHeader>

    <main class="sr-container">
      <!-- Hero 主视觉（建筑极简风 + 真实实景图） -->
      <section class="hero-card sr-card">
        <div class="hero-left">
          <div class="hero-eyebrow">SmartRent · 房源直管 · 智能水电与门锁监测</div>
          <h1>找到采光通透、账单透明的理想住处</h1>
          <p class="hero-desc">
            支持多维筛选、在线预约看房（Redis 原子防重锁）、电子合同与水电账单透明管理，配备 AI 智能找房与政策问答助手。
          </p>
          <div class="hero-stats">
            <div class="stat-item">
              <div class="stat-val">{{ summary.overview?.availableHouses ?? '-' }}</div>
              <div class="stat-lbl">空置上架房源</div>
            </div>
            <div class="stat-item">
              <div class="stat-val">{{ summary.overview?.totalCommunities ?? '-' }}</div>
              <div class="stat-lbl">合作直管社区</div>
            </div>
            <div class="stat-item">
              <div class="stat-val">{{ summary.overview?.onlineDevices ?? '-' }}/{{ summary.overview?.totalDevices ?? '-' }}</div>
              <div class="stat-lbl">在线智能设备</div>
            </div>
            <div class="stat-item">
              <div class="stat-val cache-tag">{{ summary.fromCache ? 'Redis 命中' : 'DB 实时' }}</div>
              <div class="stat-lbl">Redis DB {{ summary.redisDatabase ?? 1 }}</div>
            </div>
          </div>
          <div class="hero-actions">
            <button class="sr-btn-dark" @click="scrollToHouses">浏览在租房源</button>
            <button class="sr-btn-outline" @click="aiOpen = true">问问 AI 找房助手</button>
          </div>
        </div>
        <div class="hero-right">
          <img src="/images/smartrent/sr_banner_01.png" alt="SmartRent 精选实景" />
        </div>
      </section>

      <!-- 热门精选（Redis sr:house:hot 缓存） -->
      <section v-if="hotHouses.length" class="section-block">
        <div class="section-head">
          <div>
            <h2>热门精选房源</h2>
            <p>由 Redis 热点缓存（<code>sr:house:hot</code>）加速分发，房态变更自动失效</p>
          </div>
        </div>
        <div class="house-grid-3">
          <article
            v-for="h in hotHouses.slice(0, 3)"
            :key="'hot-' + h.houseId"
            class="house-card sr-card sr-card-hover"
            @click="goDetail(h.houseId)"
          >
            <div class="house-cover">
              <img :src="h.coverUrl || '/images/smartrent/sr_room_01.png'" :alt="h.title" />
              <span class="cover-badge">热门</span>
              <span class="sr-status-pill cover-status" :class="'sr-status-' + h.status">{{ statusText(h.status) }}</span>
            </div>
            <div class="house-body">
              <div class="house-title">{{ h.title }}</div>
              <div class="house-meta">{{ h.district }} · {{ h.communityName }} · {{ h.layout }} · {{ h.area }}㎡</div>
              <div class="house-bottom">
                <div><span class="sr-price">¥{{ h.rentPrice }}</span><span class="unit">/月</span></div>
                <span class="view-count">{{ h.viewCount || 0 }} 次浏览</span>
              </div>
            </div>
          </article>
        </div>
      </section>

      <!-- 多条件筛选 + 房源列表 -->
      <section id="house-list-anchor" class="section-block">
        <div class="section-head">
          <div>
            <h2>全部在租房源</h2>
            <p>按行政区、租赁方式、最高预算或关键词实时检索 PostgreSQL 房源库</p>
          </div>
        </div>
        <div class="filter-bar sr-card">
          <el-input v-model="query.keyword" placeholder="搜索小区、地铁、标题或标签..." clearable style="width: 240px" @keyup.enter="loadHouses" />
          <el-select v-model="query.district" placeholder="全部区域" clearable style="width: 140px" @change="loadHouses">
            <el-option v-for="d in districts" :key="d" :label="d" :value="d" />
          </el-select>
          <el-select v-model="query.rentType" placeholder="整租/合租" clearable style="width: 130px" @change="loadHouses">
            <el-option label="整租" value="整租" />
            <el-option label="合租" value="合租" />
          </el-select>
          <el-select v-model="query.maxPrice" placeholder="最高月租" clearable style="width: 140px" @change="loadHouses">
            <el-option label="2000 元以内" :value="2000" />
            <el-option label="3000 元以内" :value="3000" />
            <el-option label="4000 元以内" :value="4000" />
            <el-option label="5000 元以内" :value="5000" />
          </el-select>
          <button class="sr-btn-dark" @click="loadHouses">筛选</button>
          <button class="sr-btn-outline" @click="resetQuery">重置</button>
        </div>

        <div v-if="houses.length === 0" class="empty-box sr-card">暂未找到符合条件的房源，请放宽筛选条件。</div>
        <div v-else class="house-grid-4">
          <article
            v-for="h in houses"
            :key="h.houseId"
            class="house-card sr-card sr-card-hover"
            @click="goDetail(h.houseId)"
          >
            <div class="house-cover">
              <img :src="h.coverUrl || '/images/smartrent/sr_room_01.png'" :alt="h.title" />
              <span class="sr-status-pill cover-status" :class="'sr-status-' + h.status">{{ statusText(h.status) }}</span>
            </div>
            <div class="house-body">
              <div class="house-title">{{ h.title }}</div>
              <div class="house-meta">{{ h.district }} · {{ h.layout }} · {{ h.area }}㎡ · {{ h.orientation }}</div>
              <div class="tag-row">
                <span v-for="t in splitTags(h.tags)" :key="t" class="sr-chip">{{ t }}</span>
              </div>
              <div class="house-bottom">
                <div><span class="sr-price">¥{{ h.rentPrice }}</span><span class="unit">/月</span></div>
                <span class="rent-type">{{ h.rentType }}</span>
              </div>
            </div>
          </article>
        </div>
      </section>
    </main>

    <!-- AI 抽屉（首次打开时按需异步加载） -->
    <el-drawer v-model="aiOpen" title="SmartRent AI 找房与政策助手" size="460px" :with-header="true">
      <AiAssistant v-if="aiLoaded" scene="portal" :compact="true" />
    </el-drawer>
  </div>
</template>

<script setup>
import { ref, watch, onMounted, defineAsyncComponent } from 'vue'
import { useRouter } from 'vue-router'
import { listHotHouses, listPublicHouses, getPublicSummary } from '@/api/rental'
import { houseStatusText as statusText } from '@/utils/rentalStatus'
import PortalHeader from './components/PortalHeader.vue'

const AiAssistant = defineAsyncComponent(() => import('@/views/ai-assistant/index.vue'))

const router = useRouter()
const aiOpen = ref(false)
const aiLoaded = ref(false)
const hotHouses = ref([])
const houses = ref([])
const summary = ref({})
const districts = ['滨河区', '云湖新区', '城西区', '高新区']
const query = ref({ keyword: '', district: '', rentType: '', maxPrice: undefined })

watch(aiOpen, (opened) => {
  if (opened) aiLoaded.value = true
})

const handleLoggedOut = () => {
  aiOpen.value = false
}

const splitTags = (t) => (t ? t.split(',').slice(0, 3) : [])
const goDetail = (id) => router.push(`/portal/house/${id}`)
const scrollToHouses = () => document.getElementById('house-list-anchor')?.scrollIntoView({ behavior: 'smooth' })

const loadHouses = async () => {
  const res = await listPublicHouses(query.value)
  houses.value = res.data || []
}

const resetQuery = () => {
  query.value = { keyword: '', district: '', rentType: '', maxPrice: undefined }
  loadHouses()
}

onMounted(async () => {
  const [hotRes, sumRes] = await Promise.all([listHotHouses(), getPublicSummary(), loadHouses()])
  hotHouses.value = hotRes.data || []
  summary.value = sumRes.data || {}
})
</script>

<style lang="scss" scoped>
@use '@/styles/smartrent-portal.scss' as *;

.hero-card {
  display: grid;
  grid-template-columns: 1.15fr 1fr;
  gap: 28px;
  padding: 36px;
  overflow: hidden;
  align-items: center;
}
.hero-eyebrow {
  font-size: 12px;
  font-weight: 600;
  color: var(--accent);
  background: var(--accent-soft);
  display: inline-block;
  padding: 4px 12px;
  border-radius: 999px;
  margin-bottom: 14px;
}
.hero-left h1 {
  font-size: 32px;
  line-height: 1.25;
  margin: 0 0 12px;
  letter-spacing: -0.02em;
}
.hero-desc {
  font-size: 14px;
  line-height: 1.7;
  color: var(--ink-secondary);
  margin: 0 0 22px;
}
.hero-stats {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 12px;
  margin-bottom: 24px;
}
.stat-item {
  background: var(--bg-canvas);
  border: 1px solid var(--border-subtle);
  border-radius: 12px;
  padding: 12px;
}
.stat-val { font-size: 20px; font-weight: 700; color: var(--ink-primary); }
.stat-val.cache-tag { font-size: 14px; color: var(--success); margin-top: 4px; }
.stat-lbl { font-size: 12px; color: var(--ink-muted); margin-top: 4px; }
.hero-actions { display: flex; gap: 12px; }
.hero-right img {
  width: 100%;
  height: 310px;
  object-fit: cover;
  border-radius: 14px;
}
.section-block { margin-top: 40px; }
.section-head h2 { font-size: 22px; margin: 0 0 4px; }
.section-head p { font-size: 13px; color: var(--ink-muted); margin: 0 0 16px; }
.filter-bar {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  padding: 16px;
  margin-bottom: 20px;
  align-items: center;
}
.house-grid-3 { display: grid; grid-template-columns: repeat(3, 1fr); gap: 20px; }
.house-grid-4 { display: grid; grid-template-columns: repeat(4, 1fr); gap: 18px; }
.house-card { overflow: hidden; cursor: pointer; display: flex; flex-direction: column; }
.house-cover { position: relative; height: 180px; background: var(--bg-subtle); }
.house-cover img { width: 100%; height: 100%; object-fit: cover; }
.cover-badge {
  position: absolute; top: 10px; left: 10px;
  background: var(--accent); color: #FFF; font-size: 11px; padding: 3px 9px; border-radius: 999px;
}
.cover-status { position: absolute; top: 10px; right: 10px; }
.house-body { padding: 14px; display: flex; flex-direction: column; gap: 8px; flex: 1; }
.house-title { font-size: 15px; font-weight: 600; line-height: 1.4; }
.house-meta { font-size: 12px; color: var(--ink-muted); }
.tag-row { display: flex; flex-wrap: wrap; gap: 6px; }
.house-bottom { display: flex; justify-content: space-between; align-items: baseline; margin-top: auto; padding-top: 6px; }
.sr-price { font-size: 18px; }
.unit { font-size: 12px; color: var(--ink-muted); margin-left: 2px; }
.view-count, .rent-type { font-size: 12px; color: var(--ink-muted); }
.empty-box { padding: 48px; text-align: center; color: var(--ink-muted); }
@media (max-width: 1024px) {
  .hero-card { grid-template-columns: 1fr; }
  .house-grid-4 { grid-template-columns: repeat(2, 1fr); }
  .house-grid-3 { grid-template-columns: repeat(2, 1fr); }
}
@media (max-width: 640px) {
  .house-grid-4, .house-grid-3 { grid-template-columns: 1fr; }
  .hero-stats { grid-template-columns: repeat(2, 1fr); }
}
</style>
