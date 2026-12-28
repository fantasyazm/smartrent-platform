#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""
SmartRent Platform 真实性能与并发压测脚本

覆盖场景：
1. 热点房源查询（GET /portal/public/houses/hot）：直查 PostgreSQL vs Redis 缓存命中（300 次顺序请求）
2. 运营看板聚合（GET /rental/dashboard/stats）：多表直查 PostgreSQL vs Redis 缓存命中（200 次顺序请求）
3. 并发吞吐对比（16 并发，共 500 请求）：无缓存列表查询 vs Redis 热点缓存命中
4. 50 并发看房预约分布式锁压测（POST /portal/user/bookings）：验证 SET NX EX 防重 + PG 实落库数 + Lua 原子解锁

用法示例（Windows 请统一使用 python -X utf8）：
  python -X utf8 benchmarks/run_benchmark.py --base-url http://localhost:8088 --output benchmarks/last_result.json
"""

import argparse
import concurrent.futures
import json
import math
import os
import platform
import socket
import statistics
import subprocess
import sys
import threading
import time
from datetime import datetime
from typing import Any, Dict, List, Optional, Tuple

import requests
from requests.adapters import HTTPAdapter


class RedisRespClient:
    """轻量纯标准库 Redis RESP 客户端，用于压测精准清理缓存键与校验锁状态。"""

    def __init__(self, host: str = "127.0.0.1", port: int = 6379, db: int = 1, password: str = ""):
        self.host = host
        self.port = port
        self.db = db
        self.password = password

    def _encode(self, *args: Any) -> bytes:
        parts = [f"*{len(args)}\r\n".encode("utf-8")]
        for arg in args:
            b = str(arg).encode("utf-8")
            parts.append(f"${len(b)}\r\n".encode("utf-8"))
            parts.append(b + b"\r\n")
        return b"".join(parts)

    def _read_line(self, f) -> bytes:
        line = f.readline()
        if not line:
            raise ConnectionError("Redis connection closed unexpectedly")
        return line[:-2]

    def _read_reply(self, f) -> Any:
        line = self._read_line(f)
        prefix = line[:1]
        payload = line[1:]
        if prefix == b"+":
            return payload.decode("utf-8", errors="replace")
        if prefix == b"-":
            raise RuntimeError(f"Redis error: {payload.decode('utf-8', errors='replace')}")
        if prefix == b":":
            return int(payload)
        if prefix == b"$":
            length = int(payload)
            if length == -1:
                return None
            data = f.read(length)
            f.read(2)  # CRLF
            return data.decode("utf-8", errors="replace")
        if prefix == b"*":
            count = int(payload)
            if count == -1:
                return None
            return [self._read_reply(f) for _ in range(count)]
        raise RuntimeError(f"Unexpected Redis RESP prefix: {line!r}")

    def execute(self, *cmd: Any) -> Any:
        with socket.create_connection((self.host, self.port), timeout=5) as sock:
            f = sock.makefile("rb")
            if self.password:
                sock.sendall(self._encode("AUTH", self.password))
                self._read_reply(f)
            if self.db:
                sock.sendall(self._encode("SELECT", self.db))
                self._read_reply(f)
            sock.sendall(self._encode(*cmd))
            return self._read_reply(f)


def percentile(sorted_vals: List[float], p: float) -> float:
    if not sorted_vals:
        return 0.0
    if len(sorted_vals) == 1:
        return sorted_vals[0]
    k = (len(sorted_vals) - 1) * (p / 100.0)
    f = math.floor(k)
    c = math.ceil(k)
    if f == c:
        return sorted_vals[int(k)]
    return sorted_vals[f] + (sorted_vals[c] - sorted_vals[f]) * (k - f)


def summarize_latencies(latencies_ms: List[float], wall_seconds: float) -> Dict[str, Any]:
    s = sorted(latencies_ms)
    count = len(s)
    return {
        "requests": count,
        "wall_seconds": round(wall_seconds, 4),
        "qps": round(count / wall_seconds, 2) if wall_seconds > 0 else 0.0,
        "min_ms": round(s[0], 3) if s else 0.0,
        "avg_ms": round(statistics.mean(s), 3) if s else 0.0,
        "p50_ms": round(percentile(s, 50), 3),
        "p95_ms": round(percentile(s, 95), 3),
        "p99_ms": round(percentile(s, 99), 3),
        "max_ms": round(s[-1], 3) if s else 0.0,
    }


def create_session(pool_size: int = 64) -> requests.Session:
    sess = requests.Session()
    adapter = HTTPAdapter(pool_connections=pool_size, pool_maxsize=pool_size)
    sess.mount("http://", adapter)
    sess.mount("https://", adapter)
    return sess


def login_account(session: requests.Session, base_url: str, username: str, password: str) -> str:
    resp = session.post(
        f"{base_url}/login",
        json={"username": username, "password": password, "code": "", "uuid": ""},
        timeout=10,
    )
    resp.raise_for_status()
    data = resp.json()
    if data.get("code") != 200 or not data.get("token"):
        raise RuntimeError(
            f"登录 {username} 失败（请确认压测期间已在测试库中将 sys.account.captchaEnabled 设为 false）：{data}"
        )
    return data["token"]


def bench_hot_houses_cache(
    session: requests.Session,
    redis_client: RedisRespClient,
    base_url: str,
    admin_headers: Dict[str, str],
    iterations: int,
    warmup: int,
) -> Dict[str, Any]:
    url = f"{base_url}/portal/public/houses/hot"

    # 热身排除 JVM JIT 与首次连接池初始化干扰
    for _ in range(warmup):
        r = session.get(url, timeout=10)
        r.raise_for_status()

    redis_before_miss = session.get(f"{base_url}/rental/dashboard/redis", headers=admin_headers, timeout=10).json()["data"]

    # 1. 绕过/失效缓存直查 PostgreSQL
    miss_latencies: List[float] = []
    miss_errors = 0
    for _ in range(iterations):
        redis_client.execute("DEL", "sr:house:hot")
        t0 = time.perf_counter()
        r = session.get(url, timeout=10)
        dt_ms = (time.perf_counter() - t0) * 1000.0
        if r.status_code != 200 or r.json().get("code") != 200:
            miss_errors += 1
        miss_latencies.append(dt_ms)

    redis_after_miss = session.get(f"{base_url}/rental/dashboard/redis", headers=admin_headers, timeout=10).json()["data"]

    # 2. 预热后全部命中 Redis 缓存
    session.get(url, timeout=10).raise_for_status()
    redis_before_hit = session.get(f"{base_url}/rental/dashboard/redis", headers=admin_headers, timeout=10).json()["data"]

    hit_latencies: List[float] = []
    hit_errors = 0
    t_hit_start = time.perf_counter()
    for _ in range(iterations):
        t0 = time.perf_counter()
        r = session.get(url, timeout=10)
        dt_ms = (time.perf_counter() - t0) * 1000.0
        if r.status_code != 200 or r.json().get("code") != 200:
            hit_errors += 1
        hit_latencies.append(dt_ms)
    hit_wall = time.perf_counter() - t_hit_start

    redis_after_hit = session.get(f"{base_url}/rental/dashboard/redis", headers=admin_headers, timeout=10).json()["data"]

    miss_sum = summarize_latencies(miss_latencies, sum(miss_latencies) / 1000.0)
    miss_sum["errors"] = miss_errors
    miss_sum["redis_misses_delta"] = redis_after_miss["cacheMisses"] - redis_before_miss["cacheMisses"]

    hit_sum = summarize_latencies(hit_latencies, hit_wall)
    hit_sum["errors"] = hit_errors
    hit_sum["redis_hits_delta"] = redis_after_hit["cacheHits"] - redis_before_hit["cacheHits"]

    return {
        "endpoint": "GET /portal/public/houses/hot",
        "iterations": iterations,
        "direct_pg": miss_sum,
        "redis_cache_hit": hit_sum,
        "avg_speedup_x": round(miss_sum["avg_ms"] / hit_sum["avg_ms"], 2) if hit_sum["avg_ms"] > 0 else 0.0,
        "p95_speedup_x": round(miss_sum["p95_ms"] / hit_sum["p95_ms"], 2) if hit_sum["p95_ms"] > 0 else 0.0,
        "p99_speedup_x": round(miss_sum["p99_ms"] / hit_sum["p99_ms"], 2) if hit_sum["p99_ms"] > 0 else 0.0,
    }


def bench_dashboard_cache(
    session: requests.Session,
    redis_client: RedisRespClient,
    base_url: str,
    admin_headers: Dict[str, str],
    iterations: int,
    warmup: int,
) -> Dict[str, Any]:
    url = f"{base_url}/rental/dashboard/stats"

    for _ in range(warmup):
        r = session.get(url, headers=admin_headers, timeout=10)
        r.raise_for_status()

    # 1. 多表聚合直查 PostgreSQL
    miss_latencies: List[float] = []
    miss_verified = 0
    for _ in range(iterations):
        redis_client.execute("DEL", "sr:dashboard:stats")
        t0 = time.perf_counter()
        r = session.get(url, headers=admin_headers, timeout=10)
        dt_ms = (time.perf_counter() - t0) * 1000.0
        body = r.json()
        if r.status_code == 200 and body.get("code") == 200 and body.get("data", {}).get("fromCache") is False:
            miss_verified += 1
        miss_latencies.append(dt_ms)

    # 2. Redis 聚合缓存命中
    session.get(url, headers=admin_headers, timeout=10).raise_for_status()
    hit_latencies: List[float] = []
    hit_verified = 0
    t_hit_start = time.perf_counter()
    for _ in range(iterations):
        t0 = time.perf_counter()
        r = session.get(url, headers=admin_headers, timeout=10)
        dt_ms = (time.perf_counter() - t0) * 1000.0
        body = r.json()
        if r.status_code == 200 and body.get("code") == 200 and body.get("data", {}).get("fromCache") is True:
            hit_verified += 1
        hit_latencies.append(dt_ms)
    hit_wall = time.perf_counter() - t_hit_start

    miss_sum = summarize_latencies(miss_latencies, sum(miss_latencies) / 1000.0)
    miss_sum["from_cache_false_verified"] = miss_verified

    hit_sum = summarize_latencies(hit_latencies, hit_wall)
    hit_sum["from_cache_true_verified"] = hit_verified

    return {
        "endpoint": "GET /rental/dashboard/stats",
        "iterations": iterations,
        "direct_pg": miss_sum,
        "redis_cache_hit": hit_sum,
        "avg_speedup_x": round(miss_sum["avg_ms"] / hit_sum["avg_ms"], 2) if hit_sum["avg_ms"] > 0 else 0.0,
        "p95_speedup_x": round(miss_sum["p95_ms"] / hit_sum["p95_ms"], 2) if hit_sum["p95_ms"] > 0 else 0.0,
        "p99_speedup_x": round(miss_sum["p99_ms"] / hit_sum["p99_ms"], 2) if hit_sum["p99_ms"] > 0 else 0.0,
    }


def bench_concurrent_throughput(
    base_url: str,
    concurrency: int,
    total_requests: int,
) -> Dict[str, Any]:
    def run_endpoint(path: str) -> Dict[str, Any]:
        url = f"{base_url}{path}"
        sess = create_session(pool_size=concurrency * 2)
        # 预热
        for _ in range(10):
            sess.get(url, timeout=10).raise_for_status()

        latencies: List[float] = []
        errors = 0
        lock = threading.Lock()

        def worker(_: int) -> None:
            nonlocal errors
            t0 = time.perf_counter()
            try:
                r = sess.get(url, timeout=10)
                ok = r.status_code == 200 and r.json().get("code") == 200
            except Exception:
                ok = False
            dt_ms = (time.perf_counter() - t0) * 1000.0
            with lock:
                latencies.append(dt_ms)
                if not ok:
                    errors += 1

        t_start = time.perf_counter()
        with concurrent.futures.ThreadPoolExecutor(max_workers=concurrency) as pool:
            list(pool.map(worker, range(total_requests)))
        wall = time.perf_counter() - t_start
        sess.close()

        summary = summarize_latencies(latencies, wall)
        summary["errors"] = errors
        return summary

    pg_list = run_endpoint("/portal/public/houses")
    redis_hot = run_endpoint("/portal/public/houses/hot")
    return {
        "concurrency": concurrency,
        "total_requests": total_requests,
        "direct_pg_house_list": pg_list,
        "redis_cached_hot_houses": redis_hot,
        "qps_speedup_x": round(redis_hot["qps"] / pg_list["qps"], 2) if pg_list["qps"] > 0 else 0.0,
    }


def query_pg_booking_count(
    psql_bin: str,
    pg_host: str,
    pg_port: int,
    pg_user: str,
    pg_db: str,
    pg_password: str,
    house_id: int,
    visit_date: str,
    time_slot: str,
) -> Optional[int]:
    env = os.environ.copy()
    if pg_password:
        env["PGPASSWORD"] = pg_password
    sql = (
        f"SELECT COUNT(*) FROM sr_booking "
        f"WHERE house_id = {house_id} AND visit_date = '{visit_date}' AND time_slot = '{time_slot}';"
    )
    try:
        out = subprocess.check_output(
            [psql_bin, "-h", pg_host, "-p", str(pg_port), "-U", pg_user, "-d", pg_db, "-t", "-A", "-c", sql],
            env=env,
            stderr=subprocess.STDOUT,
            text=True,
            timeout=10,
        ).strip()
        return int(out)
    except Exception:
        return None


def bench_concurrent_booking_lock(
    base_url: str,
    redis_client: RedisRespClient,
    tenant1_token: str,
    tenant2_token: str,
    admin_headers: Dict[str, str],
    concurrency: int,
    house_id: int,
    visit_date: str,
    time_slot: str,
    psql_bin: str,
    pg_host: str,
    pg_port: int,
    pg_user: str,
    pg_db: str,
    pg_password: str,
) -> Dict[str, Any]:
    lock_key = f"sr:booking:lock:{house_id}:{visit_date}:{time_slot}"
    redis_client.execute("DEL", lock_key)

    barrier = threading.Barrier(concurrency)
    results: List[Dict[str, Any]] = []
    res_lock = threading.Lock()
    sess = create_session(pool_size=concurrency * 2)

    def attempt(idx: int) -> None:
        is_t1 = (idx % 2 == 0)
        token = tenant1_token if is_t1 else tenant2_token
        tenant_label = "tenant1" if is_t1 else "tenant2"
        payload = {
            "houseId": house_id,
            "visitDate": visit_date,
            "timeSlot": time_slot,
            "note": f"benchmark-concurrency-{idx}",
        }
        barrier.wait(timeout=15)
        t0 = time.perf_counter()
        try:
            r = sess.post(
                f"{base_url}/portal/user/bookings",
                headers={"Authorization": f"Bearer {token}"},
                json=payload,
                timeout=15,
            )
            dt_ms = (time.perf_counter() - t0) * 1000.0
            body = r.json()
            entry = {
                "thread": idx,
                "tenant": tenant_label,
                "http_status": r.status_code,
                "code": body.get("code"),
                "msg": body.get("msg", ""),
                "booking_id": (body.get("data") or {}).get("bookingId") if isinstance(body.get("data"), dict) else None,
                "latency_ms": round(dt_ms, 3),
            }
        except Exception as exc:
            dt_ms = (time.perf_counter() - t0) * 1000.0
            entry = {
                "thread": idx,
                "tenant": tenant_label,
                "http_status": 0,
                "code": -1,
                "msg": str(exc),
                "booking_id": None,
                "latency_ms": round(dt_ms, 3),
            }
        with res_lock:
            results.append(entry)

    t_wall_start = time.perf_counter()
    with concurrent.futures.ThreadPoolExecutor(max_workers=concurrency) as pool:
        futs = [pool.submit(attempt, i) for i in range(concurrency)]
        for f in futs:
            f.result()
    wall_sec = time.perf_counter() - t_wall_start

    succeeded = [r for r in results if r["http_status"] == 200 and r["code"] == 200]
    blocked = [r for r in results if r["http_status"] == 200 and r["code"] != 200]
    exceptions = [r for r in results if r["http_status"] != 200]

    lock_value_after = redis_client.execute("GET", lock_key)
    lock_ttl_after = redis_client.execute("TTL", lock_key)

    pg_rows_direct = query_pg_booking_count(
        psql_bin, pg_host, pg_port, pg_user, pg_db, pg_password, house_id, visit_date, time_slot
    )

    # 通过管理端列表接口交叉核验落库数
    api_bookings = sess.get(
        f"{base_url}/rental/booking/list",
        headers=admin_headers,
        params={"houseId": house_id, "visitDate": visit_date},
        timeout=10,
    ).json().get("data", [])
    api_matched = [b for b in api_bookings if b.get("timeSlot") == time_slot]

    # 验证 Lua 原子解锁防越权与正常释放
    lua_unlock_check: Dict[str, Any] = {}
    if len(succeeded) == 1 and succeeded[0]["booking_id"] is not None:
        win = succeeded[0]
        win_id = win["booking_id"]
        win_token = tenant1_token if win["tenant"] == "tenant1" else tenant2_token
        other_token = tenant2_token if win["tenant"] == "tenant1" else tenant1_token

        # 1. 非持锁租客尝试取消 -> 必须返回 403 且锁仍保留
        r_forbid = sess.put(
            f"{base_url}/portal/user/bookings/{win_id}/cancel",
            headers={"Authorization": f"Bearer {other_token}"},
            timeout=10,
        ).json()
        lock_after_forbid = redis_client.execute("GET", lock_key)

        # 2. 合法持锁租客取消 -> Lua 校验通过并释放锁
        r_cancel = sess.put(
            f"{base_url}/portal/user/bookings/{win_id}/cancel",
            headers={"Authorization": f"Bearer {win_token}"},
            timeout=10,
        ).json()
        lock_after_cancel = redis_client.execute("GET", lock_key)

        lua_unlock_check = {
            "winner_tenant": win["tenant"],
            "winner_booking_id": win_id,
            "cross_tenant_cancel_code": r_forbid.get("code"),
            "lock_intact_after_cross_tenant_cancel": lock_after_forbid == lock_value_after,
            "owner_cancel_code": r_cancel.get("code"),
            "lock_released_after_owner_cancel": lock_after_cancel is None,
        }

    sess.close()
    latencies = [r["latency_ms"] for r in results]
    blocked_messages: Dict[str, int] = {}
    for b in blocked:
        msg = b["msg"] or "unknown"
        blocked_messages[msg] = blocked_messages.get(msg, 0) + 1

    return {
        "endpoint": "POST /portal/user/bookings",
        "concurrency": concurrency,
        "target_slot": {"houseId": house_id, "visitDate": visit_date, "timeSlot": time_slot},
        "succeeded_count": len(succeeded),
        "blocked_count": len(blocked),
        "exception_count": len(exceptions),
        "blocked_reasons": blocked_messages,
        "redis_lock_key": lock_key,
        "redis_lock_holder_after_rush": lock_value_after,
        "redis_lock_ttl_seconds": lock_ttl_after,
        "pg_direct_row_count": pg_rows_direct,
        "api_matched_row_count": len(api_matched),
        "latency_summary": summarize_latencies(latencies, wall_sec),
        "lua_unlock_verification": lua_unlock_check,
    }


def main() -> None:
    parser = argparse.ArgumentParser(description="SmartRent 真实缓存加速比与分布式锁压测脚本")
    parser.add_argument("--base-url", default=os.getenv("SMARTRENT_BASE_URL", "http://127.0.0.1:8088"))
    parser.add_argument("--redis-host", default=os.getenv("REDIS_HOST", "127.0.0.1"))
    parser.add_argument("--redis-port", type=int, default=int(os.getenv("REDIS_PORT", "6379")))
    parser.add_argument("--redis-db", type=int, default=int(os.getenv("REDIS_DATABASE", "1")))
    parser.add_argument("--redis-password", default=os.getenv("REDIS_PASSWORD", ""))
    parser.add_argument("--hot-iterations", type=int, default=300)
    parser.add_argument("--dashboard-iterations", type=int, default=200)
    parser.add_argument("--throughput-concurrency", type=int, default=16)
    parser.add_argument("--throughput-requests", type=int, default=500)
    parser.add_argument("--lock-concurrency", type=int, default=50)
    parser.add_argument("--warmup", type=int, default=20)
    parser.add_argument("--admin-user", default=os.getenv("BENCH_ADMIN_USER", "admin"))
    parser.add_argument("--admin-pass", default=os.getenv("BENCH_ADMIN_PASS", "admin123"))
    parser.add_argument("--tenant1-user", default=os.getenv("BENCH_TENANT1_USER", "tenant1"))
    parser.add_argument("--tenant1-pass", default=os.getenv("BENCH_TENANT1_PASS", "123456"))
    parser.add_argument("--tenant2-user", default=os.getenv("BENCH_TENANT2_USER", "tenant2"))
    parser.add_argument("--tenant2-pass", default=os.getenv("BENCH_TENANT2_PASS", "123456"))
    parser.add_argument("--psql-bin", default=os.getenv("PSQL_BIN", "psql"))
    parser.add_argument("--pg-host", default=os.getenv("PGHOST", "127.0.0.1"))
    parser.add_argument("--pg-port", type=int, default=int(os.getenv("PGPORT", "5432")))
    parser.add_argument("--pg-user", default=os.getenv("DB_USERNAME", "postgres"))
    parser.add_argument("--pg-db", default=os.getenv("POSTGRES_DB", "smartrent"))
    parser.add_argument("--pg-password", default=os.getenv("DB_PASSWORD", ""))
    parser.add_argument("--output", default="")
    args = parser.parse_args()

    base_url = args.base_url.rstrip("/")
    redis_client = RedisRespClient(args.redis_host, args.redis_port, args.redis_db, args.redis_password)
    session = create_session(pool_size=32)

    print("[1/5] 登录压测账号（admin / tenant1 / tenant2）...")
    admin_token = login_account(session, base_url, args.admin_user, args.admin_pass)
    tenant1_token = login_account(session, base_url, args.tenant1_user, args.tenant1_pass)
    tenant2_token = login_account(session, base_url, args.tenant2_user, args.tenant2_pass)
    admin_headers = {"Authorization": f"Bearer {admin_token}"}

    print(f"[2/5] 热点房源缓存对比压测（{args.hot_iterations} 次直查 PG vs {args.hot_iterations} 次 Redis 缓存命中）...")
    hot_result = bench_hot_houses_cache(
        session, redis_client, base_url, admin_headers, args.hot_iterations, args.warmup
    )

    print(f"[3/5] 运营看板聚合缓存对比压测（{args.dashboard_iterations} 次直查 PG vs {args.dashboard_iterations} 次 Redis 缓存命中）...")
    dashboard_result = bench_dashboard_cache(
        session, redis_client, base_url, admin_headers, args.dashboard_iterations, max(10, args.warmup // 2)
    )

    print(f"[4/5] {args.throughput_concurrency} 并发（共 {args.throughput_requests} 请求）吞吐量对比压测...")
    throughput_result = bench_concurrent_throughput(
        base_url, args.throughput_concurrency, args.throughput_requests
    )

    print(f"[5/5] {args.lock_concurrency} 并发看房预约分布式锁压测（SET NX EX + Lua 原子解锁）...")
    lock_result = bench_concurrent_booking_lock(
        base_url=base_url,
        redis_client=redis_client,
        tenant1_token=tenant1_token,
        tenant2_token=tenant2_token,
        admin_headers=admin_headers,
        concurrency=args.lock_concurrency,
        house_id=1,
        visit_date="2099-12-25",
        time_slot="10:00-12:00",
        psql_bin=args.psql_bin,
        pg_host=args.pg_host,
        pg_port=args.pg_port,
        pg_user=args.pg_user,
        pg_db=args.pg_db,
        pg_password=args.pg_password,
    )

    session.close()

    report = {
        "timestamp": datetime.now().strftime("%Y-%m-%d %H:%M:%S"),
        "environment": {
            "os": f"{platform.system()} {platform.release()} ({platform.machine()})",
            "python": platform.python_version(),
            "cpu_count": os.cpu_count(),
            "base_url": base_url,
            "redis_db": args.redis_db,
        },
        "hot_houses_cache": hot_result,
        "dashboard_stats_cache": dashboard_result,
        "concurrent_throughput": throughput_result,
        "booking_lock_50_concurrency": lock_result,
    }

    text = json.dumps(report, ensure_ascii=False, indent=2)
    print("\n=== BENCHMARK RESULT JSON ===")
    print(text)

    if args.output:
        os.makedirs(os.path.dirname(os.path.abspath(args.output)), exist_ok=True)
        with open(args.output, "w", encoding="utf-8") as fp:
            fp.write(text + "\n")
        print(f"\nResult saved to: {args.output}")


if __name__ == "__main__":
    main()
