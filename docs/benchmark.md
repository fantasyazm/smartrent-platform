# SmartRent Platform 性能与高并发分布式锁实测报告

本文档记录在本地真实 PostgreSQL 18 + Redis + Spring Boot 4 环境下，使用可复现压测脚本 [`benchmarks/run_benchmark.py`](../benchmarks/run_benchmark.py) 采集的实测性能与并发一致性数据。

---

## 1. 测试环境与方法

### 1.1 软硬件环境
| 项目 | 配置详情 |
| :--- | :--- |
| **操作系统** | Windows 11 x64（Python 报告平台标识 `Windows 10 (AMD64)`） |
| **CPU 核心数** | 16 逻辑处理器 |
| **JDK / 运行时** | Oracle JDK 21.0.1 LTS（Spring Boot 4.1.2 / Apache Tomcat 11.0.27） |
| **数据库** | PostgreSQL 18（本地 `127.0.0.1:5432`，独立干净演示库，完整导入 6 份初始化 SQL） |
| **缓存与锁** | Redis（本地 `127.0.0.1:6379`，业务独立使用 `DB 1`） |
| **压测客户端** | Python 3.10.11（`python -X utf8 benchmarks/run_benchmark.py`，`requests.Session` HTTP Keep-Alive 连接池 + 原生 RESP 客户端） |
| **测试时间** | `2026-12-28 18:31:57` |

### 1.2 测试方法说明
- **场景 1（热点房源缓存加速比）**：针对 `GET /portal/public/houses/hot`，先热身 20 次消除 JVM JIT 与连接池初始化干扰；直查组在每次请求前精准删除 `sr:house:hot` 强制穿透至 PostgreSQL（通过 `/rental/dashboard/redis` 核验 `cacheMisses` 增量严格等于 300）；缓存组预热 1 次后连续请求 300 次（核验 `cacheHits` 增量严格等于 300）。
- **场景 2（多表聚合看板缓存加速比）**：针对 `GET /rental/dashboard/stats`（聚合房源/合同/预约/账单/工单/IoT 告警多表统计），热身 10 次后执行 200 次直查 PostgreSQL（核验 200/200 返回 `fromCache=false`）对比 200 次 Redis 缓存命中（核验 200/200 返回 `fromCache=true`）。
- **场景 3（16 并发吞吐对比）**：16 并发线程共发起 500 次请求，对比无缓存列表查询（`GET /portal/public/houses`）与 Redis 缓存热点房源接口（`GET /portal/public/houses/hot`）的吞吐量与尾延迟。
- **场景 4（50 并发预约分布式锁压测）**：使用 `threading.Barrier(50)` 同步唤醒 50 个并发线程（`tenant1` 与 `tenant2` 交替身份），同时 `POST /portal/user/bookings` 抢占同一房源同一预约时段（`houseId=1, visitDate=2099-12-25, timeSlot=10:00-12:00`），并分别通过 `psql` 直查数据库与管理端接口交叉核验实际落库行数；随后验证非持锁租客越权取消（403 + 锁保留）与持锁租客正常取消（200 + Lua 原子解锁删除锁键）。

---

## 2. 核心实测结果汇总

### 2.1 场景 1：热点房源缓存命中加速比（`GET /portal/public/houses/hot`，300 次顺序请求）

| 模式 | 请求数 | 错误数 | 缓存统计核验 | Min (ms) | Avg (ms) | P50 (ms) | P95 (ms) | P99 (ms) | Max (ms) | 顺序 QPS |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| **直查 PostgreSQL** | 300 | 0 | `cacheMisses +300` | 5.114 | 8.850 | 8.128 | 13.140 | 17.910 | 36.229 | 112.99 |
| **Redis 缓存命中** | 300 | 0 | `cacheHits +300` | 2.281 | 3.682 | 3.441 | 5.534 | 6.069 | 23.530 | 267.28 |
| **加速比 / 降幅** | — | — | **100% 命中** | **2.24×** | **2.40× (-58.4%)** | **2.36× (-57.7%)** | **2.37× (-57.9%)** | **2.95× (-66.1%)** | — | **2.37×** |

### 2.2 场景 2：多表聚合运营看板缓存加速比（`GET /rental/dashboard/stats`，200 次顺序请求）

| 模式 | 请求数 | 响应来源核验 | Min (ms) | Avg (ms) | P50 (ms) | P95 (ms) | P99 (ms) | Max (ms) | 顺序 QPS |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| **直查 PostgreSQL** | 200 | `fromCache=false` (200/200) | 9.514 | 15.102 | 14.125 | 21.482 | 26.738 | 44.951 | 66.22 |
| **Redis 缓存命中** | 200 | `fromCache=true` (200/200) | 2.923 | 5.008 | 4.620 | 7.703 | 10.918 | 27.272 | 197.51 |
| **加速比 / 降幅** | — | **100% 命中** | **3.25×** | **3.02× (-66.8%)** | **3.06× (-67.3%)** | **2.79× (-64.1%)** | **2.45× (-59.2%)** | — | **2.98×** |

### 2.3 场景 3：16 并发（共 500 请求）吞吐量对比

| 接口路径 | 并发度 | 总请求数 | 错误数 | Avg (ms) | P50 (ms) | P95 (ms) | P99 (ms) | 并发 QPS |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| `GET /portal/public/houses`（无缓存直查 PG） | 16 | 500 | 0 | 30.582 | 29.567 | 47.839 | 59.811 | 503.62 |
| `GET /portal/public/houses/hot`（Redis 缓存命中） | 16 | 500 | 0 | 23.954 | 22.501 | 39.813 | 49.399 | **637.51（1.27×）** |

> 注：本机单节点演示数据集规模较小（8 套房源、4 个小区），PostgreSQL 本地回环查询基线延迟本就较低；随着房源表记录增长与跨表关联增多，Redis 缓存对多表聚合与热点读接口的加速收益将进一步扩大（如上述多表看板聚合已达 **3.02×**）。

### 2.4 场景 4：50 并发预约分布式锁防重压测（`POST /portal/user/bookings`）

| 核验维度 | 实测结果 | 判定 |
| :--- | :--- | :---: |
| **并发线程数（Barrier 同步触发）** | `50`（`tenant1` 与 `tenant2` 交替身份） | — |
| **抢约成功数（HTTP 200 & `code=200`）** | **`1`**（胜出者 `tenant1`，`bookingId=5`） | PASS |
| **分布式锁拦截数（HTTP 200 & `code=500`）** | **`49`**（全部命中 `SET NX EX` 返回时段已锁定提示） | PASS |
| **异常 / 5xx / 网络失败数** | **`0`** | PASS |
| **PostgreSQL 直查实落库行数（`sr_booking`）** | **`1`**（与管理端接口交叉查询结果一致） | PASS |
| **Redis 锁键与持有者** | `sr:booking:lock:1:2099-12-25:10:00-12:00` = `tenant:102`（TTL `7200s`） | PASS |
| **跨租客越权取消校验** | `tenant2` 尝试取消 `bookingId=5` 返回 `403`，Redis 锁保持不变 | PASS |
| **持锁租客 Lua 原子解锁校验** | `tenant1` 取消 `bookingId=5` 返回 `200`，Lua 校验通过并立即删除锁键 | PASS |
| **50 并发批次耗时** | 总耗时 `0.2093s`，Avg `172.303 ms`，P95 `190.929 ms`，P99 `193.154 ms` | — |

---

## 3. 原始实测输出 JSON

```json
{
  "timestamp": "2026-12-28 18:31:57",
  "environment": {
    "os": "Windows 10 (AMD64)",
    "python": "3.10.11",
    "cpu_count": 16,
    "base_url": "http://127.0.0.1:8088",
    "redis_db": 1
  },
  "hot_houses_cache": {
    "endpoint": "GET /portal/public/houses/hot",
    "iterations": 300,
    "direct_pg": {
      "requests": 300,
      "wall_seconds": 2.6551,
      "qps": 112.99,
      "min_ms": 5.114,
      "avg_ms": 8.85,
      "p50_ms": 8.128,
      "p95_ms": 13.14,
      "p99_ms": 17.91,
      "max_ms": 36.229,
      "errors": 0,
      "redis_misses_delta": 300
    },
    "redis_cache_hit": {
      "requests": 300,
      "wall_seconds": 1.1224,
      "qps": 267.28,
      "min_ms": 2.281,
      "avg_ms": 3.682,
      "p50_ms": 3.441,
      "p95_ms": 5.534,
      "p99_ms": 6.069,
      "max_ms": 23.53,
      "errors": 0,
      "redis_hits_delta": 300
    },
    "avg_speedup_x": 2.4,
    "p95_speedup_x": 2.37,
    "p99_speedup_x": 2.95
  },
  "dashboard_stats_cache": {
    "endpoint": "GET /rental/dashboard/stats",
    "iterations": 200,
    "direct_pg": {
      "requests": 200,
      "wall_seconds": 3.0205,
      "qps": 66.22,
      "min_ms": 9.514,
      "avg_ms": 15.102,
      "p50_ms": 14.125,
      "p95_ms": 21.482,
      "p99_ms": 26.738,
      "max_ms": 44.951,
      "from_cache_false_verified": 200
    },
    "redis_cache_hit": {
      "requests": 200,
      "wall_seconds": 1.0126,
      "qps": 197.51,
      "min_ms": 2.923,
      "avg_ms": 5.008,
      "p50_ms": 4.62,
      "p95_ms": 7.703,
      "p99_ms": 10.918,
      "max_ms": 27.272,
      "from_cache_true_verified": 200
    },
    "avg_speedup_x": 3.02,
    "p95_speedup_x": 2.79,
    "p99_speedup_x": 2.45
  },
  "concurrent_throughput": {
    "concurrency": 16,
    "total_requests": 500,
    "direct_pg_house_list": {
      "requests": 500,
      "wall_seconds": 0.9928,
      "qps": 503.62,
      "min_ms": 11.742,
      "avg_ms": 30.582,
      "p50_ms": 29.567,
      "p95_ms": 47.839,
      "p99_ms": 59.811,
      "max_ms": 67.592,
      "errors": 0
    },
    "redis_cached_hot_houses": {
      "requests": 500,
      "wall_seconds": 0.7843,
      "qps": 637.51,
      "min_ms": 6.22,
      "avg_ms": 23.954,
      "p50_ms": 22.501,
      "p95_ms": 39.813,
      "p99_ms": 49.399,
      "max_ms": 72.483,
      "errors": 0
    },
    "qps_speedup_x": 1.27
  },
  "booking_lock_50_concurrency": {
    "endpoint": "POST /portal/user/bookings",
    "concurrency": 50,
    "target_slot": {
      "houseId": 1,
      "visitDate": "2099-12-25",
      "timeSlot": "10:00-12:00"
    },
    "succeeded_count": 1,
    "blocked_count": 49,
    "exception_count": 0,
    "blocked_reasons": {
      "该房源 2099-12-25 10:00-12:00 时段已被抢约锁定，请更换时段": 49
    },
    "redis_lock_key": "sr:booking:lock:1:2099-12-25:10:00-12:00",
    "redis_lock_holder_after_rush": "tenant:102",
    "redis_lock_ttl_seconds": 7200,
    "pg_direct_row_count": 1,
    "api_matched_row_count": 1,
    "latency_summary": {
      "requests": 50,
      "wall_seconds": 0.2093,
      "qps": 238.92,
      "min_ms": 156.351,
      "avg_ms": 172.303,
      "p50_ms": 169.154,
      "p95_ms": 190.929,
      "p99_ms": 193.154,
      "max_ms": 193.775
    },
    "lua_unlock_verification": {
      "winner_tenant": "tenant1",
      "winner_booking_id": 5,
      "cross_tenant_cancel_code": 403,
      "lock_intact_after_cross_tenant_cancel": true,
      "owner_cancel_code": 200,
      "lock_released_after_owner_cancel": true
    }
  }
}
```

---

## 4. 复现压测步骤

```bash
# 1. 启动本地 PostgreSQL 18、Redis 与 SmartRent 后端（监听 8088）
#    压测期间可在测试库中将 sys_config.sys.account.captchaEnabled 临时置为 false

# 2. 执行压测脚本（Windows 建议使用 python -X utf8）
python -X utf8 benchmarks/run_benchmark.py \
  --base-url http://127.0.0.1:8088 \
  --hot-iterations 300 \
  --dashboard-iterations 200 \
  --throughput-concurrency 16 \
  --throughput-requests 500 \
  --lock-concurrency 50

# 3. 压测结束后执行幂等还原脚本恢复演示数据
psql -h 127.0.0.1 -U postgres -d smartrent -f sql/postgresql/reset_demo_data.sql
```
