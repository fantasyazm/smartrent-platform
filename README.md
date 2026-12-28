# SmartRent Platform — 智慧租房与房源运维全栈管理平台

![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.1.2-6DB33F?logo=springboot&logoColor=white)
![Java](https://img.shields.io/badge/Java-21%20LTS-007396?logo=openjdk&logoColor=white)
![Vue 3](https://img.shields.io/badge/Vue-3.5%20%2B%20Vite%206-4FC08D?logo=vuedotjs&logoColor=white)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-18-336791?logo=postgresql&logoColor=white)
![Redis](https://img.shields.io/badge/Redis-Lua%20Lock%20%2B%20SCAN-DC382D?logo=redis&logoColor=white)
![Spring AI](https://img.shields.io/badge/Spring%20AI-2.0%20Tool%20Calling-18181B)
![Tests](https://img.shields.io/badge/JUnit%205-15%2F15%20Passed-2EA44F)
![Benchmark](https://img.shields.io/badge/50%20Concurrency%20Lock-1%20Win%20%2F%2049%20Blocked%20%2F%200%20Err-0969DA)
![License](https://img.shields.io/badge/License-MIT-blue)

**SmartRent Platform** 是一套面向租客、房东管家与平台运营团队的一体化智慧租房与房源运维全栈系统。后端采用 8 模块 Maven 分层架构（Spring Boot 4 + JDK 21 + MyBatis + PostgreSQL 18 + Redis + Spring AI 2.0），前端基于 Vue 3 + Vite 6 + Element Plus + ECharts 5 实现**暖白极简租客门户**与**多角色运营管理后台**双端形态。

---

## 核心工程亮点

- **生产级 Redis 分布式锁（`SET NX EX` + Lua 原子校验释放）**：看房预约时段抢占使用 `SET key holder NX EX` 互斥锁，取消/驳回释放锁时通过 `DefaultRedisScript<Long>` 执行 Lua 原子脚本校验持有者标识（`GET == ARGV[1]` 再 `DEL`），杜绝超时或异常场景下误删他人锁；50 并发同槽位压测实测 **1 成功 / 49 拦截 / 0 异常 / PostgreSQL 仅落库 1 条**。
- **热点缓存加速 + 非阻塞 `SCAN` 键观测**：热门房源、房源详情与运营看板聚合统计独立存放于 Redis DB 1，写操作触发主动失效；全链路移除阻塞型 `KEYS` 命令（含 `SrRedisService`、`RedisCache` 与 `CacheController`），统一升级为 `ScanOptions` 游标遍历 `SCAN`，避免阻塞 Redis 主线程。
- **Spring Security + JWT + RBAC 细粒度鉴权与多租户隔离**：覆盖管理员、房东管家、租客三角色权限矩阵，接口级 `@PreAuthorize` 鉴权与租客个人中心归属强校验（防越权取消他人预约/支付他人账单），AI 对话历史严格按 `(user_id, conversation_id)` 隔离。
- **Spring AI 2.0 多工具编排与 SSE 流式问答**：基于 `@Tool` 注解封装 6 个实时 PostgreSQL 查询工具（房源筛选、详情、预约工单、合同账单、IoT 告警、平台概览）+ 1 个本地 Markdown 政策知识库检索工具，前端通过 Fetch SSE 逐块渲染；未配置有效 API Key 时自动返回友好中文降级回复，保障接口零 500 报错。
- **租赁与 IoT 运维全业务闭环**：打通房源台账 → 预约抢锁与审批 → 合同签约自动流转房态并生成押金/首期租金账单 → 退租恢复空置 → 智能门锁/水电表异常上报命中 `sr_alert_rule` 阈值自动触发告警。
- **完整自动化验收与可复现压测**：6 组 **15/15 JUnit 5 集成测试**（含 Lua 原子解锁、20 线程并发互斥、SCAN 游标收集、缓存失效、合同账单、IoT 告警、RBAC 与 AI 隔离）、OpenAPI 3 分组文档及可一键复现的 Python 压测脚本。

---

## 系统架构图

```mermaid
flowchart TB
    subgraph FE["前端双端形态（Vue 3 + Vite 6 + Element Plus + ECharts 5）"]
        PORTAL["租客门户 (/portal)<br/>房源筛选 / 详情收藏 / 在线预约 / 我的账单 / AI 找房"]
        ADMIN["运营管理后台 (/)<br/>ECharts 看板 / 房源合同账单 / IoT 告警 / Redis SCAN 监控 / AI 运维"]
    end

    subgraph GW["接入与安全层（Spring Boot 4 / Tomcat 11）"]
        SEC["Spring Security + JWT Filter + RBAC @PreAuthorize"]
        DOC["Springdoc OpenAPI 3 (/v3/api-docs/{rental,ai,system})"]
    end

    subgraph MOD["8 模块分层业务架构（sr-backend）"]
        RENTAL["sr-rental<br/>房源 / 预约锁 / 合同账单 / 工单 / IoT 告警规则引擎"]
        AI["sr-ai (Spring AI 2.0)<br/>SSE 流式对话 / 6 DB @Tool + 1 Policy KB @Tool / 无 Key 降级"]
        SYS["sr-system / sr-framework / sr-quartz / sr-common<br/>用户角色菜单 / 审计日志 / 定时任务 / SCAN RedisCache"]
    end

    subgraph DATA["存储与外部模型"]
        PG[("PostgreSQL 18<br/>12 张业务表 + ai_message + RBAC 系统表")]
        REDIS[("Redis (DB 1)<br/>热点缓存 TTL / SET NX + Lua 锁 / SCAN 监控")]
        KB["docs/knowledge/*.md<br/>租房合同 / 预约 / 报修 SLA 知识库"]
        LLM["OpenAI 兼容大模型 API<br/>(DashScope / Qwen / DeepSeek)"]
    end

    PORTAL & ADMIN -->|HTTP / Fetch SSE| SEC
    SEC --> RENTAL & AI & SYS
    SEC --> DOC
    RENTAL --> PG & REDIS
    AI --> RENTAL & PG & KB & LLM
    SYS --> PG & REDIS
```

---

## 核心链路时序图

### 1. 看房预约分布式锁（`SET NX EX` + Lua 原子校验释放）

```mermaid
sequenceDiagram
    autonumber
    participant T1 as 租客 A (并发线程 1)
    participant T2 as 租客 B (并发线程 2..50)
    participant SVC as SrRentalService
    participant RDS as Redis (DB 1)
    participant PG as PostgreSQL 18

    par 50 并发同步抢约同一房源同时段
        T1->>SVC: POST /portal/user/bookings (houseId, date, slot)
        T2->>SVC: POST /portal/user/bookings (houseId, date, slot)
    end

    SVC->>RDS: SET sr:booking:lock:{h}:{d}:{s} "tenant:102" NX EX 7200
    RDS-->>SVC: OK (仅租客 A 抢锁成功)
    SVC->>RDS: SET sr:booking:lock:{h}:{d}:{s} "tenant:103" NX EX 7200
    RDS-->>SVC: nil (其余 49 并发立即被拦截)
    SVC-->>T2: 返回时段已锁定提示（不打穿数据库）

    SVC->>PG: 二次校验有效预约槽位 + INSERT sr_booking + 审计与消息
    PG-->>SVC: 落库成功 (仅 1 条记录)
    SVC->>RDS: 淘汰 sr:dashboard:stats 看板缓存
    SVC-->>T1: 200 OK (返回预约单)

    Note over T2,RDS: 非持锁者尝试取消 → 业务归属校验 403 且 Lua 锁值不匹配，杜绝误删他人锁
    T1->>SVC: PUT /portal/user/bookings/{id}/cancel
    SVC->>PG: 更新状态为已取消
    SVC->>RDS: EVAL Lua(if GET(K)==ARGV[1] then DEL(K) else 0 end)
    RDS-->>SVC: 1 (原子解锁成功)
```

### 2. Spring AI Tool Calling 与 SSE 流式对话链路

```mermaid
sequenceDiagram
    autonumber
    participant U as 租客 / 运营人员
    participant FE as Vue 3 AI 助手 (Fetch SSE)
    participant CTL as AiChatController
    participant SVC as AiChatService
    participant LLM as OpenAI 兼容模型
    participant TOOLS as SrAiTools (7 @Tool)
    participant DB as PostgreSQL / Policy KB

    U->>FE: 输入自然语言提问（如查空置房源或未处理告警）
    FE->>CTL: POST /ai/chat/stream (JWT + conversationId)
    CTL->>SVC: 绑定当前 userId 保存用户消息 (user_id, conversation_id) 隔离
    alt 未配置有效 AI_API_KEY
        SVC-->>FE: SSE 推送友好中文降级回复（不抛 500）
    else 已配置有效 API Key
        SVC->>LLM: ChatClient.prompt().tools(srAiTools).stream()
        LLM->>TOOLS: 触发 @Tool 调用（如 searchAvailableHouses / queryDeviceAlerts）
        TOOLS->>DB: 执行实时 SQL 查询或检索 docs/knowledge/*.md
        DB-->>TOOLS: 返回结构化 JSON / 政策段落
        TOOLS-->>LLM: 回传工具结果
        LLM-->>SVC: 流式输出最终答案 Chunk
        SVC-->>FE: SSE event:delta 逐块推送并安全渲染 Markdown
        SVC->>DB: 持久化完整助手回复至 ai_message
    end
```

---

## 本机实测性能与压测结论

完整压测环境、测试方法与原始 JSON 输出详见 **[`docs/benchmark.md`](docs/benchmark.md)**，压测脚本位于 [`benchmarks/run_benchmark.py`](benchmarks/run_benchmark.py)（基于本地 PostgreSQL 18 + Redis DB 1 + Spring Boot 4 实机采集，零虚构数据）：

| 压测场景 | 对照组（直查 PostgreSQL） | 实验组（Redis 缓存 / 分布式锁） | 实测收益与核验结果 |
| :--- | :--- | :--- | :--- |
| **热点房源缓存** (`GET /portal/public/houses/hot`, 300 次) | Avg `8.85 ms` / P95 `13.14 ms` / P99 `17.91 ms` / QPS `112.99` | Avg `3.68 ms` / P95 `5.53 ms` / P99 `6.07 ms` / QPS `267.28` | 平均加速 **2.40×**，P99 降 **66.1%**（**2.95×**），0 错 |
| **运营看板聚合缓存** (`GET /rental/dashboard/stats`, 200 次) | Avg `15.10 ms` / P95 `21.48 ms` / P99 `26.74 ms` / QPS `66.22` | Avg `5.01 ms` / P95 `7.70 ms` / P99 `10.92 ms` / QPS `197.51` | 平均加速 **3.02×**，P95 降 **64.1%**，200/200 命中 |
| **16 并发吞吐压测** (500 请求) | `/portal/public/houses`：`503.62 QPS`（Avg `30.58 ms`） | `/portal/public/houses/hot`：**`637.51 QPS`**（Avg `23.95 ms`） | 并发吞吐提升 **1.27×**，错误率 **0%** |
| **50 并发抢约分布式锁** (`POST /portal/user/bookings`) | 50 并发线程同步 Barrier 抢占同一房源同一时段 | **成功 `1` / 拦截 `49` / 异常 `0`** | `psql` 直查实落库 **`1` 条**；越权取消返回 `403` 锁不变，持锁人取消经 Lua 原子释放 |

### 自动化测试与构建验证
- **后端集成测试（`mvn -B test`）**：6 个测试类共 **15/15 全部通过**（0 Failures, 0 Errors, 0 Skipped），覆盖 Lua 原子解锁与 20 线程互斥、`SCAN` 游标遍历、房源缓存读写失效、合同自动生成账单、IoT 阈值告警、RBAC 权限矩阵与 AI 会话隔离。
- **前端生产构建（`npm ci && npm run build:prod`）**：Vite 6.4.1 转换 `2,481` 个模块并生成 Gzip 静态资源，构建耗时 **50.45s**（总耗时含依赖安装 98.71s），退出码 `0`。

---

## 界面预览（脱敏实机截图）

### 租客门户首页（暖白极简风格 + Redis 热点分发）
![SmartRent 租客门户首页](docs/images/portal-home.png)

### 运营数据看板（ECharts 4 图表 + Redis DB 1 SCAN 实时监控）
![SmartRent 运营数据看板与 Redis 监控](docs/images/admin-dashboard.png)

### Spring AI 智能找房与运维助手（7 `@Tool` + SSE 流式对话）
![SmartRent AI 智能助手](docs/images/ai-assistant.png)

---

## 目录结构

```text
smartrent-platform/
├── .env.example                 # 零密钥环境变量模板
├── docker-compose.yml           # PostgreSQL 18 + Redis 7 + 后端 + 前端编排配置
├── .github/workflows/ci.yml     # GitHub Actions CI（JDK 21 Maven 测试 + Node 22 前端构建）
├── benchmarks/
│   └── run_benchmark.py         # 可复现缓存加速比与 50 并发分布式锁压测脚本
├── docs/
│   ├── benchmark.md             # 本机真实压测报告与原始 JSON 输出
│   ├── images/                  # 脱敏界面实机截图
│   ├── knowledge/               # 租房合同/预约/报修 SLA 本地政策知识库
│   └── smartrent-apipost-collection.json
├── sql/postgresql/              # PostgreSQL 18 初始化脚本与幂等演示数据还原脚本
├── sr-backend/                  # Spring Boot 4 八模块 Maven 工程（含 Dockerfile）
└── sr-frontend/                 # Vue 3 + Vite 6 前端工程（含 Dockerfile 与 nginx.conf）
```

---

## 快速启动指南

### 方式一：本地源码启动（已实测验证）

#### 1. 准备环境变量与数据库
1. 复制环境变量模板并按本地配置填写：
   ```bash
   cp .env.example .env
   ```
2. 在 PostgreSQL 18 中创建 `smartrent` 数据库，并按顺序导入初始化 SQL：
   ```bash
   createdb -U postgres smartrent
   psql -U postgres -d smartrent -v ON_ERROR_STOP=1 -f sql/postgresql/ry_20260417.pg.sql
   psql -U postgres -d smartrent -v ON_ERROR_STOP=1 -f sql/postgresql/quartz.pg.sql
   psql -U postgres -d smartrent -v ON_ERROR_STOP=1 -f sql/postgresql/sr_schema.pg.sql
   psql -U postgres -d smartrent -v ON_ERROR_STOP=1 -f sql/postgresql/sr_menu.pg.sql
   psql -U postgres -d smartrent -v ON_ERROR_STOP=1 -f sql/postgresql/sr_data.pg.sql
   psql -U postgres -d smartrent -v ON_ERROR_STOP=1 -f sql/postgresql/fix_sequences.pg.sql
   ```
3. 启动本地 Redis（默认 `127.0.0.1:6379`，应用自动使用 `DB 1`）。

#### 2. 启动后端（JDK 21 + Maven 3.9+）
```bash
cd sr-backend
export DB_URL=jdbc:postgresql://localhost:5432/smartrent
export DB_USERNAME=postgres
export DB_PASSWORD=<your_pg_password>
export DRUID_USERNAME=admin
export DRUID_PASSWORD=<your_druid_password>
export JWT_SECRET=<at_least_32_bytes_secret>

# 运行全部 15 项 JUnit 5 集成测试
mvn -B test

# 打包并启动（默认监听 8088）
mvn -B package -DskipTests
java -Dfile.encoding=UTF-8 -jar sr-admin/target/sr-admin.jar
```

#### 3. 启动前端（Node.js 20+）
```bash
cd sr-frontend
npm ci
npm run dev
```

启动后访问：
- **租客门户**：`http://localhost:8098/portal`
- **管理后台**：`http://localhost:8098`
- **OpenAPI 文档**：`http://localhost:8088/swagger-ui.html`

内置演示账号：
| 角色 | 账号 | 默认密码 | 说明 |
| :--- | :--- | :--- | :--- |
| 管理员 | `admin` | `admin123` | 全局运营、告警规则与系统配置 |
| 房东管家 | `landlord1` | `123456` | 房源管理、预约审批与运营看板 |
| 租客用户 | `tenant1` / `tenant2` | `123456` | 门户找房、看房预约、账单缴费与 AI 找房 |

### 方式二：Docker Compose 编排

> 说明：`docker-compose.yml`、前后端 `Dockerfile` 与 `nginx.conf` 已按生产多阶段构建规范配置并对齐数据库初始化顺序，当前尚未在本地 Docker 引擎中执行容器镜像构建测试，部署前请先复制 `.env.example` 为 `.env` 并修改默认密码与 `JWT_SECRET`。

```bash
cp .env.example .env
# 编辑 .env 替换 POSTGRES_PASSWORD / DB_PASSWORD / DRUID_PASSWORD / JWT_SECRET
docker compose up -d --build
```

---

## 作者与开源协议

- **Author**: Fantasy（`fantasyazm@outlook.com`）
- **License**: [MIT License](LICENSE)
