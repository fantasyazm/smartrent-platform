# SmartRent Platform 性能基准与并发压测工具

本目录提供两套可复现 Python 压测脚本，均兼容 Windows / Linux / macOS（Windows 环境统一使用 `python -X utf8` 执行）：

| 脚本 | 依赖 | 覆盖场景 | 适用目的 |
| :--- | :--- | :--- | :--- |
| [`concurrent_bench.py`](./concurrent_bench.py) | 仅 Python 标准库（零外部依赖） | 公开汇总接口缓存命中（`GET /portal/public/summary`）+ 并发看房抢约防重锁（`POST /portal/user/bookings`），输出 JSON / Markdown | 快速复现实验、CI/离线 Mock 自测、跨平台轻量并发验证 |
| [`run_benchmark.py`](./run_benchmark.py) | `requests` + 原生 RESP 客户端 | 热点房源缓存对比、多表看板聚合对比、并发吞吐对比、50 并发抢约锁 + PostgreSQL 实落库核验 + Lua 原子解锁 | 全量缓存加速比与数据库一致性深度实测（详见 [`docs/benchmark.md`](../docs/benchmark.md)） |

---

## 1. 离线自测模式（Mock HTTP）

无需启动后端、PostgreSQL 或 Redis，脚本会在本地 `127.0.0.1` 随机空闲端口启动临时 Mock HTTP 服务，验证并发调度、百分位统计、防重锁断言与 JSON / Markdown 输出逻辑。

> 注意：Mock 模式仅用于验证压测脚本自身的正确性与输出格式，其延迟与 QPS 数值不代表真实后端 + PostgreSQL + Redis 性能。

```bash
# 查看命令行参数帮助
python -X utf8 benchmarks/concurrent_bench.py --help

# 执行离线 Mock 自测（默认 16 并发 / 200 请求，支持自定义并发度与输出格式）
python -X utf8 benchmarks/concurrent_bench.py --mock-self-test --concurrency 16 --requests 200
```

---

## 2. 真实服务压测模式

前提：已启动 SmartRent 后端（默认监听 `http://127.0.0.1:8088`）、PostgreSQL 与 Redis（DB 1）。

### 2.1 公开汇总接口缓存命中压测（免登录）

```bash
python -X utf8 benchmarks/concurrent_bench.py \
  --base-url http://127.0.0.1:8088 \
  --scenario public-summary \
  --concurrency 16 \
  --requests 200 \
  --format both
```

输出字段包含：`requests`、`succeeded`、`errors`、`cache_hit_rate_pct`（基于 `data.fromCache` 统计）、`avg_ms`、`p50_ms`、`p95_ms`、`p99_ms`、`qps`。

### 2.2 并发看房抢约防重锁校验（需租客 Token）

通过 `--token` 传入已登录租客的 JWT（避免验证码拦截），或在压测环境临时关闭登录验证码后传入 `--username` / `--password`：

```bash
python -X utf8 benchmarks/concurrent_bench.py \
  --base-url http://127.0.0.1:8088 \
  --scenario all \
  --concurrency 16 \
  --requests 200 \
  --booking-concurrency 20 \
  --token "<YOUR_TENANT_JWT>" \
  --house-id 1 \
  --visit-date 2099-12-30 \
  --time-slot 14:00-16:00 \
  --output-json benchmarks/last_concurrent_result.json \
  --output-md benchmarks/last_concurrent_result.md
```

输出字段包含：`succeeded`（抢约成功数，预期为 `1`）、`blocked`（分布式锁拦截数，预期为 `concurrency - 1`）、`success_to_block_ratio`、`block_rate_pct`、`lock_invariant_passed`、`p50_ms`、`p95_ms`、`p99_ms`、`qps`。默认在压测完成后调用取消接口释放测试时段锁（可传 `--no-cleanup` 保留现场）。

### 2.3 全量 PG vs Redis 对比压测

如需复现完整的直查 PostgreSQL 与 Redis 缓存命中加速比及 50 并发锁 + `psql` 落库核验，请安装 `requests` 后执行 [`run_benchmark.py`](./run_benchmark.py)，具体步骤与历史实测结果见 [`docs/benchmark.md`](../docs/benchmark.md)。

```bash
pip install requests
python -X utf8 benchmarks/run_benchmark.py --base-url http://127.0.0.1:8088
```
