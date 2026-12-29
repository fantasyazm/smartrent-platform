<template>
  <div class="sr-portal">
    <PortalHeader subtitle="房源详情" @logged-out="handleLoggedOut">
      <template #links>
        <button class="sr-btn-ghost" @click="router.push('/portal')">返回房源列表</button>
        <button class="sr-btn-ghost" @click="router.push('/portal/my')">我的空间</button>
      </template>
    </PortalHeader>

    <main class="sr-container" v-if="house">
      <div class="detail-grid">
        <div class="detail-left">
          <div class="sr-card img-box">
            <img :src="activeImg" :alt="house.title" />
          </div>
          <div v-if="gallery.length > 1" class="thumb-row">
            <img
              v-for="img in gallery"
              :key="img"
              :src="img"
              :class="{ active: img === activeImg }"
              @click="activeImg = img"
            />
          </div>

          <section class="sr-card info-block">
            <div class="info-top">
              <span class="sr-status-pill" :class="'sr-status-' + house.status">{{ statusText(house.status) }}</span>
              <span class="view-tip">浏览量 {{ house.viewCount }}（详情经 Redis <code>sr:house:detail:{{ house.houseId }}</code> 缓存）</span>
            </div>
            <h1>{{ house.title }}</h1>
            <div class="price-row">
              <span class="sr-price big">¥{{ house.rentPrice }}</span>
              <span class="unit">/月（押金 ¥{{ house.depositPrice }}）</span>
            </div>
            <div class="spec-grid">
              <div><label>所在小区</label><strong>{{ house.communityName }}（{{ house.district }}）</strong></div>
              <div><label>地铁交通</label><strong>{{ house.subwayLine || '暂无' }}</strong></div>
              <div><label>户型面积</label><strong>{{ house.layout }} · {{ house.area }}㎡</strong></div>
              <div><label>楼层朝向</label><strong>{{ house.floorInfo }} · {{ house.orientation }}</strong></div>
              <div><label>租赁方式</label><strong>{{ house.rentType }}</strong></div>
              <div><label>楼栋房号</label><strong>{{ house.buildingNo }} {{ house.roomNo }}</strong></div>
            </div>
            <div class="tag-row">
              <span v-for="t in tags" :key="t" class="sr-chip">{{ t }}</span>
            </div>
            <p class="desc-text">{{ house.description }}</p>
          </section>
        </div>

        <aside class="detail-right">
          <div class="sr-card booking-card">
            <h3>预约实地看房</h3>
            <p class="sub">提交后将通过 <strong>Redis SET NX EX</strong> 原子锁定该时段，防止并发重约。</p>
            <el-form :model="form" label-position="top">
              <el-form-item label="看房日期">
                <el-date-picker
                  v-model="form.visitDate"
                  type="date"
                  value-format="YYYY-MM-DD"
                  placeholder="选择日期"
                  style="width: 100%"
                />
              </el-form-item>
              <el-form-item label="预约时段">
                <el-select v-model="form.timeSlot" style="width: 100%">
                  <el-option label="09:00-11:00" value="09:00-11:00" />
                  <el-option label="11:00-13:00" value="11:00-13:00" />
                  <el-option label="14:00-16:00" value="14:00-16:00" />
                  <el-option label="16:00-18:00" value="16:00-18:00" />
                  <el-option label="18:00-20:00" value="18:00-20:00" />
                </el-select>
              </el-form-item>
              <el-form-item label="备注留言">
                <el-input v-model="form.note" type="textarea" :rows="3" placeholder="例如：想了解物业费与停车位情况" />
              </el-form-item>
            </el-form>
            <button
              class="sr-btn-dark full"
              :disabled="!canBook || submitting"
              @click="handleBook"
            >
              {{ canBook ? (submitting ? '提交中...' : '立即预约看房') : '当前房态暂不可预约' }}
            </button>
            <button class="sr-btn-outline full" style="margin-top: 10px" :disabled="favLoading" @click="handleFavorite">
              {{ favorited ? '已收藏（点击取消）' : '收藏房源' }}
            </button>
            <div class="landlord-box">
              <div>负责房东/管家：<strong>{{ house.landlordName }}</strong></div>
              <div class="tip">演示租客账号：<code>tenant1 / 123456</code></div>
            </div>
          </div>
        </aside>
      </div>
    </main>
  </div>
</template>

<script setup>
import { ref, computed, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { getPublicHouse, getMyFavorites, submitMyBooking, toggleFavorite } from '@/api/rental'
import { isAuthExpiredError } from '@/utils/auth'
import useUserStore from '@/store/modules/user'
import PortalHeader from './components/PortalHeader.vue'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()
const house = ref(null)
const activeImg = ref('')
const favorited = ref(false)
const favLoading = ref(false)
const submitting = ref(false)

const tomorrow = new Date(Date.now() + 86400000).toISOString().slice(0, 10)
const form = ref({ visitDate: tomorrow, timeSlot: '14:00-16:00', note: '' })

const gallery = computed(() => {
  if (!house.value) return []
  const g = house.value.galleryUrls ? house.value.galleryUrls.split(',').filter(Boolean) : []
  return g.length ? g : [house.value.coverUrl || '/images/smartrent/sr_room_01.png']
})
const tags = computed(() => (house.value?.tags ? house.value.tags.split(',') : []))
const canBook = computed(() => house.value && ['1', '2'].includes(house.value.status))
const statusText = (s) => ({ '0': '待审核', '1': '空置上架', '2': '预约中', '3': '已出租', '4': '维护中' }[s] || '未知')

const ensureLogin = () => {
  if (!userStore.token) {
    ElMessage.warning('请先登录账号后再操作')
    router.push({ path: '/login', query: { redirect: route.fullPath } })
    return false
  }
  return true
}

let detailRequestSeq = 0

const loadFavoriteState = async (houseId, seq = detailRequestSeq) => {
  if (!userStore.token || !houseId) {
    if (seq === detailRequestSeq) {
      favorited.value = false
    }
    return
  }
  try {
    const res = await getMyFavorites()
    if (seq !== detailRequestSeq) return
    const list = Array.isArray(res.data) ? res.data : []
    favorited.value = list.some(item => Number(item.houseId) === Number(houseId))
  } catch {
    if (seq === detailRequestSeq) {
      favorited.value = false
    }
  }
}

const loadHouseDetail = async (houseId) => {
  if (!houseId) return
  const seq = ++detailRequestSeq
  favorited.value = false
  const res = await getPublicHouse(houseId)
  if (seq !== detailRequestSeq) return
  house.value = res.data
  activeImg.value = gallery.value[0] || ''
  await loadFavoriteState(house.value?.houseId || houseId, seq)
}

const handleLoggedOut = () => {
  favorited.value = false
}

const handleFavorite = async () => {
  if (!ensureLogin() || favLoading.value || !house.value) return
  favLoading.value = true
  try {
    const res = await toggleFavorite(house.value.houseId)
    favorited.value = Boolean(res.data?.favorited)
    ElMessage.success(favorited.value ? '已加入收藏' : '已取消收藏')
  } catch (err) {
    if (isAuthExpiredError(err)) {
      favorited.value = false
      ElMessage.warning('登录状态已过期，请重新登录后操作')
      router.push({ path: '/login', query: { redirect: route.fullPath } })
    }
  } finally {
    favLoading.value = false
  }
}

const handleBook = async () => {
  if (!ensureLogin()) return
  if (!form.value.visitDate || !form.value.timeSlot) {
    ElMessage.warning('请选择看房日期与时段')
    return
  }
  submitting.value = true
  try {
    await submitMyBooking({
      houseId: house.value.houseId,
      visitDate: form.value.visitDate,
      timeSlot: form.value.timeSlot,
      note: form.value.note
    })
    ElMessage.success('预约提交成功！已为您锁定该时段，请等待房东审核。')
    router.push('/portal/my')
  } catch (err) {
    if (isAuthExpiredError(err)) {
      ElMessage.warning('登录状态已过期，请重新登录后再预约')
      router.push({ path: '/login', query: { redirect: route.fullPath } })
    }
  } finally {
    submitting.value = false
  }
}

watch(
  () => route.params.id,
  (newId) => {
    if (newId) {
      loadHouseDetail(newId)
    }
  },
  { immediate: true }
)

watch(
  () => userStore.token,
  (tk) => {
    if (!tk) {
      favorited.value = false
    } else if (route.params.id) {
      loadFavoriteState(house.value?.houseId || route.params.id)
    }
  }
)
</script>

<style lang="scss" scoped>
@use '@/styles/smartrent-portal.scss' as *;

.detail-grid { display: grid; grid-template-columns: 1.5fr 1fr; gap: 24px; align-items: start; }
.img-box { overflow: hidden; padding: 10px; }
.img-box img { width: 100%; height: 390px; object-fit: cover; border-radius: 12px; }
.thumb-row { display: flex; gap: 10px; margin-top: 10px; }
.thumb-row img { width: 92px; height: 64px; object-fit: cover; border-radius: 10px; cursor: pointer; border: 2px solid transparent; }
.thumb-row img.active { border-color: var(--ink-primary); }
.info-block { padding: 24px; margin-top: 20px; }
.info-top { display: flex; justify-content: space-between; align-items: center; }
.view-tip { font-size: 12px; color: var(--ink-muted); }
.info-block h1 { font-size: 24px; margin: 12px 0; }
.price-row { margin-bottom: 18px; }
.sr-price.big { font-size: 28px; }
.unit { color: var(--ink-muted); font-size: 13px; margin-left: 4px; }
.spec-grid {
  display: grid; grid-template-columns: repeat(2, 1fr); gap: 12px;
  padding: 16px; background: var(--bg-canvas); border-radius: 12px; margin-bottom: 16px;
}
.spec-grid label { display: block; font-size: 12px; color: var(--ink-muted); margin-bottom: 2px; }
.spec-grid strong { font-size: 14px; font-weight: 600; }
.tag-row { display: flex; flex-wrap: wrap; gap: 8px; margin-bottom: 14px; }
.desc-text { font-size: 14px; line-height: 1.75; color: var(--ink-secondary); margin: 0; }
.booking-card { padding: 24px; position: sticky; top: 84px; }
.booking-card h3 { margin: 0 0 6px; font-size: 18px; }
.booking-card .sub { font-size: 12px; color: var(--ink-muted); margin: 0 0 18px; line-height: 1.5; }
.full { width: 100%; }
.full:disabled { background: #DCD9D2; color: #8E8C86; cursor: not-allowed; }
.landlord-box { margin-top: 18px; padding-top: 14px; border-top: 1px solid var(--border-subtle); font-size: 13px; color: var(--ink-secondary); }
.landlord-box .tip { font-size: 12px; color: var(--ink-muted); margin-top: 6px; }
@media (max-width: 900px) { .detail-grid { grid-template-columns: 1fr; } }
</style>
