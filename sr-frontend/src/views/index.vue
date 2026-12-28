<template>
  <div class="app-container sr-home">
    <el-row :gutter="20">
      <el-col :sm="24" :lg="14">
        <h2>SmartRent 智慧租房与房源运维管理平台</h2>
        <p class="intro">
          面向租客、房东管家与平台运营团队的一体化全栈平台，涵盖房源发布与筛选、Redis 分布式锁防重预约、电子租约与自动账单生成、IoT 智能水电门锁异常告警闭环，以及基于 Spring AI Tool Calling 的多工具流式问答助手。
        </p>
        <p>
          <b>当前版本：</b><span>v{{ version }}</span>
        </p>
        <p class="actions">
          <el-button type="primary" color="#18181B" @click="goDashboard">进入运营看板</el-button>
          <el-button plain @click="goPortal">打开租客门户</el-button>
          <el-button plain @click="goTarget('https://github.com/fantasyazm/smartrent-platform')">GitHub 仓库</el-button>
        </p>
      </el-col>
      <el-col :sm="24" :lg="10">
        <h3>核心技术栈</h3>
        <el-row :gutter="16">
          <el-col :span="12">
            <h4>后端工程</h4>
            <ul>
              <li>Spring Boot 4 / JDK 21</li>
              <li>Spring Security + JWT + RBAC</li>
              <li>MyBatis + PostgreSQL 18</li>
              <li>Redis (DB 1) + Lua + SCAN</li>
              <li>Spring AI 2.0 Tool Calling</li>
              <li>Springdoc OpenAPI 3</li>
            </ul>
          </el-col>
          <el-col :span="12">
            <h4>前端工程</h4>
            <ul>
              <li>Vue 3 + Vite 6</li>
              <li>Pinia + Vue Router 4</li>
              <li>Element Plus</li>
              <li>ECharts 5 数据可视化</li>
              <li>Fetch SSE 流式渲染</li>
              <li>双端路由架构（门户 + 后台）</li>
            </ul>
          </el-col>
        </el-row>
      </el-col>
    </el-row>
  </div>
</template>

<script setup name="Index">
import { ref } from 'vue'
import { useRouter } from 'vue-router'

const router = useRouter()
const version = ref('3.9.2')

function goDashboard() {
  router.push('/rental/dashboard')
}

function goPortal() {
  router.push('/portal')
}

function goTarget(url) {
  window.open(url, '_blank')
}
</script>

<style scoped lang="scss">
.sr-home {
  color: #3f3f46;
  font-size: 14px;
  line-height: 1.75;

  h2 {
    margin: 0 0 12px;
    font-size: 24px;
    color: #18181b;
  }

  h3 {
    margin: 0 0 12px;
    font-size: 18px;
    color: #18181b;
  }

  h4 {
    margin: 0 0 8px;
    font-size: 14px;
    color: #18181b;
  }

  ul {
    padding-left: 18px;
    margin: 0;
  }

  .actions {
    margin-top: 16px;
  }
}
</style>
