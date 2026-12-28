<template>
  <header class="sr-portal-nav">
    <div class="sr-portal-nav-inner">
      <div class="sr-brand" @click="router.push('/portal')">
        <img src="/images/smartrent/ic_app_logo.svg" alt="SmartRent" />
        <span>SmartRent</span>
        <span v-if="subtitle" class="sr-brand-sub">{{ subtitle }}</span>
      </div>
      <div class="sr-nav-links">
        <slot name="links" />
        <button class="sr-btn-outline" @click="router.push('/index')">管理后台</button>
        <template v-if="!isLoggedIn">
          <button class="sr-btn-dark" @click="goLogin">登录</button>
        </template>
        <template v-else>
          <button
            class="sr-btn-dark sr-user-pill"
            :title="`当前账号：${userDisplay}`"
            @click="router.push('/portal/my')"
          >
            {{ userDisplay }}
          </button>
          <button class="sr-btn-logout" @click="handleLogout">退出登录</button>
        </template>
      </div>
    </div>
  </header>
</template>

<script setup>
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import useUserStore from '@/store/modules/user'
import useTagsViewStore from '@/store/modules/tagsView'

defineProps({
  subtitle: {
    type: String,
    default: '智慧租房'
  }
})

const emit = defineEmits(['logged-out'])
const route = useRoute()
const router = useRouter()
const userStore = useUserStore()
const tagsViewStore = useTagsViewStore()

const isLoggedIn = computed(() => Boolean(userStore.token))
const userDisplay = computed(() => userStore.nickName || userStore.name || '个人中心')

const goLogin = () => {
  router.push({ path: '/login', query: { redirect: route.fullPath } })
}

const handleLogout = async () => {
  try {
    await ElMessageBox.confirm('确定退出当前登录账号吗？', '退出登录', {
      confirmButtonText: '确定退出',
      cancelButtonText: '取消',
      type: 'warning'
    })
  } catch {
    return
  }
  await userStore.logOut()
  tagsViewStore.delAllViews()
  ElMessage.success('已退出登录')
  emit('logged-out')
}
</script>

<style lang="scss" scoped>
@use '@/styles/smartrent-portal.scss' as *;

.sr-user-pill {
  max-width: 160px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.sr-btn-logout {
  background: transparent;
  color: var(--ink-secondary);
  border: 1px solid var(--border-subtle);
  padding: 8px 14px;
  border-radius: 999px;
  font-size: 13px;
  cursor: pointer;
  transition: all 0.2s ease;
}

.sr-btn-logout:hover {
  color: var(--danger);
  border-color: var(--danger);
  background: var(--danger-bg);
}
</style>
