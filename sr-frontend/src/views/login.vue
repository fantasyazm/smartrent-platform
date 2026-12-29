<template>
  <div class="sr-login-page">
    <div class="sr-login-shell">
      <!-- 左侧品牌与实景展示 -->
      <section class="sr-login-showcase">
        <div class="showcase-top">
          <div class="brand-row" @click="goPortal">
            <img src="/images/smartrent/ic_app_logo.svg" alt="SmartRent" />
            <div>
              <div class="brand-name">SmartRent</div>
              <div class="brand-sub">智慧租房与房源运维管理平台</div>
            </div>
          </div>
          <button type="button" class="portal-back-btn" @click="goPortal">
            返回租客门户 →
          </button>
        </div>

        <div class="showcase-visual">
          <img src="/images/smartrent/sr_banner_01.png" alt="SmartRent 精选实景房源" />
        </div>

        <div class="showcase-copy">
          <div class="eyebrow">暖白建筑极简 · 全链路真实业务</div>
          <h1>房源直管、透明租约与智能运维一体化平台</h1>
          <p>
            面向租客、房东管家与平台运营团队，打通房源浏览、Redis 原子预约防重锁、电子租约、水电账单与 IoT 设备异常告警闭环。
          </p>
          <div class="feature-pills">
            <span>Redis 热点缓存与防重锁</span>
            <span>IoT 智能水电与门锁告警</span>
            <span>AI 智能找房与运维助手</span>
          </div>
        </div>
      </section>

      <!-- 右侧登录表单 -->
      <section class="sr-login-panel">
        <div class="panel-header">
          <div>
            <h2>欢迎登录</h2>
            <p>{{ title }}</p>
          </div>
          <button type="button" class="mobile-portal-link" @click="goPortal">
            返回租客门户
          </button>
        </div>

        <!-- 演示角色账号一键填充 -->
        <div class="demo-box">
          <div class="demo-title">演示角色账号快捷填充</div>
          <div class="demo-grid">
            <button
              v-for="acc in demoAccounts"
              :key="acc.username"
              type="button"
              class="demo-chip"
              :class="{ active: loginForm.username === acc.username }"
              @click="fillDemoAccount(acc)"
            >
              <span class="demo-role">{{ acc.label }}</span>
              <span class="demo-user">{{ acc.username }}</span>
              <span class="demo-desc">{{ acc.desc }}</span>
            </button>
          </div>
        </div>

        <el-form ref="loginRef" :model="loginForm" :rules="loginRules" class="login-form">
          <el-form-item prop="username">
            <el-input
              v-model="loginForm.username"
              type="text"
              size="large"
              auto-complete="off"
              placeholder="请输入账号"
            >
              <template #prefix><svg-icon icon-class="user" class="el-input__icon input-icon" /></template>
            </el-input>
          </el-form-item>

          <el-form-item prop="password">
            <el-input
              v-model="loginForm.password"
              type="password"
              size="large"
              show-password
              auto-complete="off"
              placeholder="请输入密码"
              @keyup.enter="handleLogin"
            >
              <template #prefix><svg-icon icon-class="password" class="el-input__icon input-icon" /></template>
            </el-input>
          </el-form-item>

          <el-form-item prop="code" v-if="captchaEnabled">
            <div class="captcha-row">
              <el-input
                v-model="loginForm.code"
                size="large"
                auto-complete="off"
                placeholder="请输入验证码"
                @keyup.enter="handleLogin"
              >
                <template #prefix><svg-icon icon-class="validCode" class="el-input__icon input-icon" /></template>
              </el-input>
              <div class="login-code" @click="getCode" title="点击刷新验证码">
                <img v-if="codeUrl" :src="codeUrl" class="login-code-img" alt="验证码" />
                <span v-else class="code-placeholder">加载中</span>
              </div>
            </div>
          </el-form-item>

          <div class="form-extra">
            <el-checkbox v-model="loginForm.rememberMe">记住密码</el-checkbox>
            <router-link v-if="register" class="link-type" :to="'/register'">立即注册</router-link>
          </div>

          <el-form-item style="width: 100%; margin-bottom: 12px;">
            <el-button
              :loading="loading"
              size="large"
              type="primary"
              color="#18181B"
              class="submit-btn"
              @click.prevent="handleLogin"
            >
              <span v-if="!loading">登 录 平 台</span>
              <span v-else>登 录 中...</span>
            </el-button>
          </el-form-item>
        </el-form>

        <div class="panel-footer">
          <button type="button" class="text-portal-btn" @click="goPortal">
            暂不登录，直接进入租客门户浏览房源
          </button>
        </div>
      </section>
    </div>

    <footer class="sr-login-footer">
      <span>{{ footerContent }}</span>
    </footer>
  </div>
</template>

<script setup>
import { ElMessage } from "element-plus"
import { sanitizeRedirectPath } from '@/utils/auth'
import { getCodeImg } from "@/api/login"
import Cookies from "js-cookie"
import { encrypt, decrypt } from "@/utils/jsencrypt"
import useUserStore from '@/store/modules/user'
import defaultSettings from '@/settings'

const title = import.meta.env.VITE_APP_TITLE || 'SmartRent 智慧租房与房源运维管理平台'
const footerContent = defaultSettings.footerContent
const userStore = useUserStore()
const route = useRoute()
const router = useRouter()
const { proxy } = getCurrentInstance()

const demoAccounts = [
  { label: '管理员', username: 'admin', password: 'admin123', desc: '全局运维与配置' },
  { label: '房东管家', username: 'landlord1', password: '123456', desc: '房源与预约审批' },
  { label: '租客', username: 'tenant1', password: '123456', desc: '门户看房与账单' }
]

const loginForm = ref({
  username: "admin",
  password: "admin123",
  rememberMe: false,
  code: "",
  uuid: ""
})

const loginRules = {
  username: [{ required: true, trigger: "blur", message: "请输入您的账号" }],
  password: [{ required: true, trigger: "blur", message: "请输入您的密码" }],
  code: [{ required: true, trigger: "change", message: "请输入验证码" }]
}

const codeUrl = ref("")
const loading = ref(false)
// 验证码开关
const captchaEnabled = ref(true)
// 注册开关
const register = ref(false)
const redirect = ref(undefined)

watch(route, (newRoute) => {
  redirect.value = newRoute.query && newRoute.query.redirect
}, { immediate: true })

function goPortal() {
  router.push('/portal')
}

function fillDemoAccount(acc) {
  loginForm.value.username = acc.username
  loginForm.value.password = acc.password
  ElMessage.success(`已填充${acc.label}账号（${acc.username}）`)
}

function handleLogin() {
  proxy.$refs.loginRef.validate(valid => {
    if (valid) {
      loading.value = true
      if (loginForm.value.rememberMe) {
        Cookies.set("username", loginForm.value.username, { expires: 30 })
        Cookies.set("password", encrypt(loginForm.value.password), { expires: 30 })
        Cookies.set("rememberMe", loginForm.value.rememberMe, { expires: 30 })
      } else {
        Cookies.remove("username")
        Cookies.remove("password")
        Cookies.remove("rememberMe")
      }
      userStore.login(loginForm.value).then(() => {
        const query = route.query
        const otherQueryParams = Object.keys(query).reduce((acc, cur) => {
          if (cur !== "redirect") {
            acc[cur] = query[cur]
          }
          return acc
        }, {})
        const safeRedirect = sanitizeRedirectPath(redirect.value, "/")
        router.push({ path: safeRedirect, query: otherQueryParams })
      }).catch(() => {
        loading.value = false
        if (captchaEnabled.value) {
          getCode()
        }
      })
    }
  })
}

function getCode() {
  getCodeImg().then(res => {
    captchaEnabled.value = res.captchaEnabled === undefined ? true : res.captchaEnabled
    if (captchaEnabled.value) {
      codeUrl.value = "data:image/gif;base64," + res.img
      loginForm.value.uuid = res.uuid
    }
  })
}

function getCookie() {
  const username = Cookies.get("username")
  const password = Cookies.get("password")
  const rememberMe = Cookies.get("rememberMe")
  if (username !== undefined) loginForm.value.username = username
  if (password !== undefined) loginForm.value.password = decrypt(password)
  if (rememberMe !== undefined) loginForm.value.rememberMe = Boolean(rememberMe)
}

getCode()
getCookie()
</script>

<style lang="scss" scoped>
.sr-login-page {
  min-height: 100vh;
  background: radial-gradient(circle at top left, #F4EFE6 0%, #FAF9F6 46%, #F3F1EC 100%);
  color: #18181B;
  display: flex;
  flex-direction: column;
  justify-content: center;
  align-items: center;
  padding: 28px 20px 56px;
  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", "PingFang SC", "Microsoft YaHei", sans-serif;
}

.sr-login-shell {
  width: 100%;
  max-width: 1040px;
  display: grid;
  grid-template-columns: 1.12fr 0.92fr;
  background: #FFFFFF;
  border: 1px solid #E8E5DF;
  border-radius: 24px;
  overflow: hidden;
  box-shadow: 0 24px 60px rgba(24, 24, 27, 0.06);
}

.sr-login-showcase {
  background: #FAF9F6;
  padding: 32px 34px;
  border-right: 1px solid #E8E5DF;
  display: flex;
  flex-direction: column;
  gap: 20px;
}

.showcase-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.brand-row {
  display: flex;
  align-items: center;
  gap: 12px;
  cursor: pointer;

  img {
    width: 38px;
    height: 38px;
  }
}

.brand-name {
  font-size: 19px;
  font-weight: 700;
  color: #18181B;
  line-height: 1.2;
}

.brand-sub {
  font-size: 12px;
  color: #8B8982;
  margin-top: 2px;
}

.portal-back-btn {
  background: #FFFFFF;
  border: 1px solid #E8E5DF;
  color: #18181B;
  font-size: 13px;
  font-weight: 500;
  padding: 8px 14px;
  border-radius: 999px;
  cursor: pointer;
  transition: all 0.2s ease;

  &:hover {
    border-color: #18181B;
    background: #18181B;
    color: #FFFFFF;
  }
}

.showcase-visual {
  border-radius: 16px;
  overflow: hidden;
  border: 1px solid #E8E5DF;
  height: 220px;

  img {
    width: 100%;
    height: 100%;
    object-fit: cover;
    display: block;
  }
}

.showcase-copy {
  .eyebrow {
    display: inline-block;
    font-size: 12px;
    font-weight: 600;
    color: #B85D43;
    background: #F8ECE8;
    padding: 4px 12px;
    border-radius: 999px;
    margin-bottom: 12px;
  }

  h1 {
    font-size: 24px;
    line-height: 1.32;
    margin: 0 0 10px;
    color: #18181B;
    letter-spacing: -0.02em;
  }

  p {
    font-size: 13px;
    line-height: 1.7;
    color: #52525B;
    margin: 0 0 16px;
  }
}

.feature-pills {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;

  span {
    font-size: 12px;
    color: #52525B;
    background: #FFFFFF;
    border: 1px solid #E8E5DF;
    padding: 5px 11px;
    border-radius: 10px;
  }
}

.sr-login-panel {
  padding: 36px 38px 28px;
  display: flex;
  flex-direction: column;
  justify-content: center;
}

.panel-header {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  margin-bottom: 20px;

  h2 {
    margin: 0 0 4px;
    font-size: 24px;
    font-weight: 700;
    color: #18181B;
  }

  p {
    margin: 0;
    font-size: 13px;
    color: #8B8982;
  }
}

.mobile-portal-link {
  display: none;
  background: transparent;
  border: 1px solid #E8E5DF;
  border-radius: 999px;
  padding: 6px 12px;
  font-size: 12px;
  color: #18181B;
  cursor: pointer;
}

.demo-box {
  background: #FAF9F6;
  border: 1px solid #E8E5DF;
  border-radius: 14px;
  padding: 12px;
  margin-bottom: 20px;
}

.demo-title {
  font-size: 12px;
  font-weight: 600;
  color: #52525B;
  margin-bottom: 10px;
}

.demo-grid {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 8px;
}

.demo-chip {
  text-align: left;
  background: #FFFFFF;
  border: 1px solid #E8E5DF;
  border-radius: 10px;
  padding: 8px 10px;
  cursor: pointer;
  display: flex;
  flex-direction: column;
  gap: 2px;
  transition: all 0.18s ease;

  &:hover {
    border-color: #B85D43;
    background: #FFFBF9;
  }

  &.active {
    border-color: #18181B;
    background: #18181B;

    .demo-role,
    .demo-user {
      color: #FFFFFF;
    }

    .demo-desc {
      color: #D4D4D8;
    }
  }
}

.demo-role {
  font-size: 13px;
  font-weight: 600;
  color: #18181B;
}

.demo-user {
  font-size: 11px;
  color: #B85D43;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
}

.demo-desc {
  font-size: 11px;
  color: #8B8982;
}

.login-form {
  :deep(.el-input__wrapper) {
    border-radius: 10px;
  }

  .input-icon {
    height: 39px;
    width: 14px;
    margin-left: 0;
  }
}

.captcha-row {
  display: flex;
  gap: 10px;
  width: 100%;
  align-items: center;
}

.login-code {
  width: 124px;
  height: 40px;
  flex-shrink: 0;
  border: 1px solid #E8E5DF;
  border-radius: 10px;
  overflow: hidden;
  cursor: pointer;
  display: flex;
  align-items: center;
  justify-content: center;
  background: #FAF9F6;
}

.login-code-img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.code-placeholder {
  font-size: 12px;
  color: #8B8982;
}

.form-extra {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 18px;
}

.submit-btn {
  width: 100%;
  height: 44px;
  border-radius: 12px;
  font-size: 15px;
  font-weight: 600;
  letter-spacing: 1px;
}

.panel-footer {
  text-align: center;
  margin-top: 4px;
}

.text-portal-btn {
  background: transparent;
  border: none;
  color: #52525B;
  font-size: 13px;
  cursor: pointer;
  padding: 6px 10px;
  border-radius: 8px;
  transition: color 0.18s ease, background 0.18s ease;

  &:hover {
    color: #B85D43;
    background: #F8ECE8;
  }
}

.sr-login-footer {
  position: fixed;
  bottom: 0;
  left: 0;
  width: 100%;
  height: 40px;
  line-height: 40px;
  text-align: center;
  color: #8B8982;
  font-size: 12px;
  letter-spacing: 0.4px;
}

@media (max-width: 900px) {
  .sr-login-shell {
    grid-template-columns: 1fr;
    max-width: 460px;
  }

  .sr-login-showcase {
    display: none;
  }

  .mobile-portal-link {
    display: inline-block;
  }

  .sr-login-panel {
    padding: 28px 24px 24px;
  }
}
</style>
