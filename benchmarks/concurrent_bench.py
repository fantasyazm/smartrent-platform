#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""
SmartRent Platform 轻量跨平台并发压测与防重锁校验脚本（零第三方依赖，仅使用 Python 标准库）

覆盖场景：
1. 公开汇总接口缓存命中压测（GET /portal/public/summary）：
   统计并发下 p50 / p95 / p99 / Avg / QPS / 缓存命中率（data.fromCache）。
2. 并发看房抢约防重锁校验（POST /portal/user/bookings）：
   使用 threading.Barrier 同步触发并发抢占同一房源时段，验证严格仅 1 次成功、
   其余全部被分布式锁拦截，输出成功/拦截比、拦截率、p50 / p95 / p99 / QPS。
3. 支持离线 --mock-self-test：
   在本地 127.0.0.1 随机空闲端口拉起临时 Mock HTTP 服务执行全流程自测，
   不依赖 PostgreSQL / Redis，不占用 8088 端口。

用法示例（Windows 建议使用 python -X utf8）：
  # 离线 Mock 自测（校验脚本逻辑与 JSON / Markdown 报告输出）
  python -X utf8 benchmarks/concurrent_bench.py --mock-self-test

  # 针对本地已运行的真实 SmartRent 后端执行公开汇总压测
  python -X utf8 benchmarks/concurrent_bench.py \\
    --base-url http://127.0.0.1:8088 --scenario public-summary \\
    --concurrency 16 --requests 200

  # 同时压测公开汇总与并发抢约防重锁（提供已登录 Bearer Token）
  python -X utf8 benchmarks/concurrent_bench.py \\
    --base-url http://127.0.0.1:8088 --scenario all \\
    --concurrency 16 --requests 200 --booking-concurrency 20 \\
    --token "<YOUR_BEARER_TOKEN>"
"""

import argparse
import concurrent.futures
import http.client
import json
import math
import os
import platform
import statistics
import sys
import threading
import time
import urllib.parse
from datetime import datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any, Dict, List, Optional, Tuple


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


def http_json_request(
    base_url: str,
    method: str,
    path: str,
    headers: Optional[Dict[str, str]] = None,
    payload: Optional[Dict[str, Any]] = None,
    timeout: float = 10.0,
) -> Tuple[int, Dict[str, Any], float]:
    parsed = urllib.parse.urlsplit(base_url)
    scheme = parsed.scheme.lower()
    host = parsed.hostname or "127.0.0.1"
    port = parsed.port or (443 if scheme == "https" else 80)
    prefix = parsed.path.rstrip("/")
    full_path = f"{prefix}{path}"

    req_headers = {"Accept": "application/json", "Connection": "close"}
    body_bytes: Optional[bytes] = None
    if payload is not None:
        body_bytes = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        req_headers["Content-Type"] = "application/json; charset=utf-8"
    if headers:
        req_headers.update(headers)

    conn_cls = http.client.HTTPSConnection if scheme == "https" else http.client.HTTPConnection
    t0 = time.perf_counter()
    conn = conn_cls(host, port, timeout=timeout)
    try:
        conn.request(method, full_path, body=body_bytes, headers=req_headers)
        resp = conn.getresponse()
        raw = resp.read().decode("utf-8", errors="replace")
        dt_ms = (time.perf_counter() - t0) * 1000.0
        try:
            data = json.loads(raw) if raw else {}
        except json.JSONDecodeError:
            data = {"raw": raw}
        return resp.status, data, dt_ms
    finally:
        conn.close()


def login_for_token(base_url: str, username: str, password: str, timeout: float) -> str:
    status, data, _ = http_json_request(
        base_url=base_url,
        method="POST",
        path="/login",
        payload={"username": username, "password": password, "code": "", "uuid": ""},
        timeout=timeout,
    )
    if status != 200 or data.get("code") != 200 or not data.get("token"):
        raise RuntimeError(
            f"登录 {username} 失败（若验证码已开启，请改用 --token 直接传入有效 JWT）：status={status}, body={data}"
        )
    return str(data["token"])


def run_public_summary_benchmark(
    base_url: str,
    concurrency: int,
    total_requests: int,
    warmup: int,
    timeout: float,
) -> Dict[str, Any]:
    path = "/portal/public/summary"

    # 预热触发缓存回填，避免首次冷启动统计失真
    for _ in range(max(0, warmup)):
        http_json_request(base_url, "GET", path, timeout=timeout)

    latencies: List[float] = []
    succeeded = 0
    errors = 0
    cache_hits = 0
    cache_misses = 0
    cache_unknown = 0
    lock = threading.Lock()

    def worker(_: int) -> None:
        nonlocal succeeded, errors, cache_hits, cache_misses, cache_unknown
        try:
            status, body, dt_ms = http_json_request(base_url, "GET", path, timeout=timeout)
            ok = status == 200 and body.get("code") == 200
            data_obj = body.get("data") if isinstance(body, dict) else None
            from_cache = data_obj.get("fromCache") if isinstance(data_obj, dict) else None
        except Exception:
            dt_ms = 0.0
            ok = False
            from_cache = None

        with lock:
            latencies.append(dt_ms)
            if ok:
                succeeded += 1
                if from_cache is True:
                    cache_hits += 1
                elif from_cache is False:
                    cache_misses += 1
                else:
                    cache_unknown += 1
            else:
                errors += 1

    t_start = time.perf_counter()
    with concurrent.futures.ThreadPoolExecutor(max_workers=concurrency) as pool:
        list(pool.map(worker, range(total_requests)))
    wall = time.perf_counter() - t_start

    summary = summarize_latencies(latencies, wall)
    known_cache_total = cache_hits + cache_misses
    cache_hit_rate = round((cache_hits / known_cache_total) * 100.0, 2) if known_cache_total > 0 else None

    return {
        "endpoint": f"GET {path}",
        "concurrency": concurrency,
        "warmup": warmup,
        "succeeded": succeeded,
        "errors": errors,
        "error_rate_pct": round((errors / total_requests) * 100.0, 2) if total_requests > 0 else 0.0,
        "cache_hits": cache_hits,
        "cache_misses": cache_misses,
        "cache_unknown": cache_unknown,
        "cache_hit_rate_pct": cache_hit_rate,
        **summary,
    }


def run_booking_lock_benchmark(
    base_url: str,
    token: str,
    concurrency: int,
    house_id: int,
    visit_date: str,
    time_slot: str,
    timeout: float,
    cleanup_booking: bool = True,
) -> Dict[str, Any]:
    path = "/portal/user/bookings"
    headers = {"Authorization": f"Bearer {token}"}
    barrier = threading.Barrier(concurrency)
    results: List[Dict[str, Any]] = []
    lock = threading.Lock()

    def attempt(idx: int) -> None:
        payload = {
            "houseId": house_id,
            "visitDate": visit_date,
            "timeSlot": time_slot,
            "note": f"concurrent-bench-{idx}",
        }
        barrier.wait(timeout=max(10.0, timeout))
        try:
            status, body, dt_ms = http_json_request(
                base_url, "POST", path, headers=headers, payload=payload, timeout=timeout
            )
            data_obj = body.get("data") if isinstance(body, dict) else None
            booking_id = data_obj.get("bookingId") if isinstance(data_obj, dict) else None
            entry = {
                "thread": idx,
                "http_status": status,
                "code": body.get("code") if isinstance(body, dict) else -1,
                "msg": str(body.get("msg", "")) if isinstance(body, dict) else "",
                "booking_id": booking_id,
                "latency_ms": dt_ms,
            }
        except Exception as exc:
            entry = {
                "thread": idx,
                "http_status": 0,
                "code": -1,
                "msg": str(exc),
                "booking_id": None,
                "latency_ms": 0.0,
            }
        with lock:
            results.append(entry)

    t_start = time.perf_counter()
    with concurrent.futures.ThreadPoolExecutor(max_workers=concurrency) as pool:
        futs = [pool.submit(attempt, i) for i in range(concurrency)]
        for f in futs:
            f.result()
    wall = time.perf_counter() - t_start

    succeeded_list = [r for r in results if r["http_status"] == 200 and r["code"] == 200]
    blocked_list = [r for r in results if r["http_status"] == 200 and r["code"] not in (200, 401)]
    auth_errors = [r for r in results if r["http_status"] == 401 or (r["http_status"] == 200 and r["code"] == 401)]
    other_errors = [r for r in results if r not in succeeded_list and r not in blocked_list and r not in auth_errors]

    blocked_reasons: Dict[str, int] = {}
    for item in blocked_list:
        msg = item["msg"] or f"code={item['code']}"
        blocked_reasons[msg] = blocked_reasons.get(msg, 0) + 1

    cleanup_result: Optional[Dict[str, Any]] = None
    if cleanup_booking and len(succeeded_list) == 1 and succeeded_list[0]["booking_id"] is not None:
        win_id = succeeded_list[0]["booking_id"]
        try:
            c_status, c_body, _ = http_json_request(
                base_url, "PUT", f"/portal/user/bookings/{win_id}/cancel", headers=headers, timeout=timeout
            )
            cleanup_result = {
                "booking_id": win_id,
                "http_status": c_status,
                "code": c_body.get("code") if isinstance(c_body, dict) else None,
            }
        except Exception as exc:
            cleanup_result = {"booking_id": win_id, "error": str(exc)}

    latencies = [r["latency_ms"] for r in results]
    summary = summarize_latencies(latencies, wall)
    succeeded_count = len(succeeded_list)
    blocked_count = len(blocked_list)
    error_count = len(auth_errors) + len(other_errors)
    block_rate_pct = round((blocked_count / concurrency) * 100.0, 2) if concurrency > 0 else 0.0

    return {
        "endpoint": f"POST {path}",
        "concurrency": concurrency,
        "target_slot": {"houseId": house_id, "visitDate": visit_date, "timeSlot": time_slot},
        "succeeded": succeeded_count,
        "blocked": blocked_count,
        "auth_errors": len(auth_errors),
        "errors": error_count,
        "success_to_block_ratio": f"{succeeded_count}:{blocked_count}",
        "block_rate_pct": block_rate_pct,
        "lock_invariant_passed": (
            succeeded_count == 1 and blocked_count == concurrency - 1 and error_count == 0
        ),
        "blocked_reasons": blocked_reasons,
        "cleanup": cleanup_result,
        **summary,
    }


def render_markdown(report: Dict[str, Any]) -> str:
    lines: List[str] = []
    mode_label = "离线 Mock 自测模式 - 非真实后端性能数据" if report["mode"] == "mock-self-test" else "真实服务压测模式"
    lines.append(f"# SmartRent 并发基准测试报告（{mode_label}）")
    lines.append("")
    env = report["environment"]
    lines.append(f"- 时间：`{report['timestamp']}`")
    lines.append(f"- 目标地址：`{env['base_url']}`")
    lines.append(f"- 运行环境：`{env['os']}` / Python `{env['python']}` / CPU `{env['cpu_count']}` 核")
    lines.append("")

    pub = report.get("public_summary")
    if pub:
        lines.append("## 1. 公开汇总接口缓存命中压测（`GET /portal/public/summary`）")
        lines.append("")
        lines.append("| 并发 | 总请求 | 成功 | 错误 | 缓存命中率 | Avg (ms) | P50 (ms) | P95 (ms) | P99 (ms) | QPS |")
        lines.append("| :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: |")
        hit_str = f"{pub['cache_hit_rate_pct']}% ({pub['cache_hits']}/{pub['cache_hits'] + pub['cache_misses']})" if pub["cache_hit_rate_pct"] is not None else "N/A"
        lines.append(
            f"| {pub['concurrency']} | {pub['requests']} | {pub['succeeded']} | {pub['errors']} | "
            f"{hit_str} | {pub['avg_ms']} | {pub['p50_ms']} | {pub['p95_ms']} | {pub['p99_ms']} | {pub['qps']} |"
        )
        lines.append("")

    lock_res = report.get("booking_lock")
    if lock_res:
        lines.append("## 2. 并发看房抢约防重锁校验（`POST /portal/user/bookings`）")
        lines.append("")
        lines.append("| 并发 | 成功数 | 锁拦截数 | 异常数 | 成功:拦截比 | 拦截率 | 防重断言 | P50 (ms) | P95 (ms) | P99 (ms) | QPS |")
        lines.append("| :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: |")
        verdict = "PASS" if lock_res["lock_invariant_passed"] else "FAIL"
        lines.append(
            f"| {lock_res['concurrency']} | {lock_res['succeeded']} | {lock_res['blocked']} | {lock_res['errors']} | "
            f"{lock_res['success_to_block_ratio']} | {lock_res['block_rate_pct']}% | {verdict} | "
            f"{lock_res['p50_ms']} | {lock_res['p95_ms']} | {lock_res['p99_ms']} | {lock_res['qps']} |"
        )
        lines.append("")

    return "\n".join(lines)


class _MockSmartRentState:
    def __init__(self) -> None:
        self.lock = threading.Lock()
        self.summary_warmed = False
        self.booking_slots: Dict[str, int] = {}
        self.next_booking_id = 100


def start_mock_server() -> Tuple[ThreadingHTTPServer, threading.Thread, str]:
    state = _MockSmartRentState()

    class MockHandler(BaseHTTPRequestHandler):
        def log_message(self, format: str, *args: Any) -> None:
            return

        def _send_json(self, status: int, body: Dict[str, Any]) -> None:
            raw = json.dumps(body, ensure_ascii=False).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(raw)))
            self.end_headers()
            self.wfile.write(raw)

        def do_GET(self) -> None:
            if self.path == "/portal/public/summary":
                with state.lock:
                    from_cache = state.summary_warmed
                    state.summary_warmed = True
                self._send_json(200, {
                    "code": 200,
                    "msg": "操作成功",
                    "data": {
                        "overview": {"totalHouses": 8, "availableHouses": 5},
                        "fromCache": from_cache,
                        "redisDatabase": 1,
                        "redisKeys": ["sr:dashboard:stats"],
                    },
                })
                return
            self._send_json(404, {"code": 404, "msg": "not found"})

        def do_POST(self) -> None:
            length = int(self.headers.get("Content-Length", "0"))
            raw = self.rfile.read(length).decode("utf-8", errors="replace") if length > 0 else "{}"
            body = json.loads(raw) if raw else {}

            if self.path == "/login":
                self._send_json(200, {"code": 200, "token": "mock-self-test-jwt-token"})
                return

            if self.path == "/portal/user/bookings":
                auth = self.headers.get("Authorization", "")
                if auth != "Bearer mock-self-test-jwt-token":
                    self._send_json(200, {"code": 401, "msg": "未授权访问"})
                    return
                slot_key = f"{body.get('houseId')}:{body.get('visitDate')}:{body.get('timeSlot')}"
                with state.lock:
                    if slot_key in state.booking_slots:
                        self._send_json(200, {
                            "code": 500,
                            "msg": f"该房源 {body.get('visitDate')} {body.get('timeSlot')} 时段已被抢约锁定，请更换时段",
                        })
                        return
                    state.next_booking_id += 1
                    bid = state.next_booking_id
                    state.booking_slots[slot_key] = bid
                self._send_json(200, {"code": 200, "msg": "操作成功", "data": {"bookingId": bid}})
                return

            self._send_json(404, {"code": 404, "msg": "not found"})

        def do_PUT(self) -> None:
            if self.path.startswith("/portal/user/bookings/") and self.path.endswith("/cancel"):
                with state.lock:
                    state.booking_slots.clear()
                self._send_json(200, {"code": 200, "msg": "预约已取消"})
                return
            self._send_json(404, {"code": 404, "msg": "not found"})

    server = ThreadingHTTPServer(("127.0.0.1", 0), MockHandler)
    port = server.server_address[1]
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    return server, thread, f"http://127.0.0.1:{port}"


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="SmartRent 跨平台并发压测与分布式防重锁校验脚本（零外部依赖，支持离线 Mock 自测）"
    )
    parser.add_argument(
        "--base-url",
        default=os.getenv("SMARTRENT_BASE_URL", "http://127.0.0.1:8088"),
        help="目标后端服务地址（默认 http://127.0.0.1:8088）",
    )
    parser.add_argument(
        "--scenario",
        choices=["all", "public-summary", "booking-lock"],
        default="all",
        help="压测场景：public-summary（公开汇总缓存）、booking-lock（并发抢约防重锁）或 all",
    )
    parser.add_argument("--concurrency", type=int, default=16, help="公开汇总压测并发数（默认 16）")
    parser.add_argument("--requests", type=int, default=200, help="公开汇总压测总请求数（默认 200）")
    parser.add_argument("--warmup", type=int, default=5, help="公开汇总压测前预热请求数（默认 5）")
    parser.add_argument(
        "--booking-concurrency",
        type=int,
        default=0,
        help="并发抢约防重锁线程数（默认与 --concurrency 一致）",
    )
    parser.add_argument("--token", default=os.getenv("SMARTRENT_BENCH_TOKEN", ""), help="抢约场景使用的 Bearer Token")
    parser.add_argument("--username", default="", help="未提供 --token 时用于 POST /login 获取 Token 的账号")
    parser.add_argument("--password", default="", help="未提供 --token 时用于 POST /login 获取 Token 的密码")
    parser.add_argument("--house-id", type=int, default=1, help="并发抢约目标房源 ID（默认 1）")
    parser.add_argument("--visit-date", default="2099-12-30", help="并发抢约目标日期（默认 2099-12-30）")
    parser.add_argument("--time-slot", default="14:00-16:00", help="并发抢约目标时段（默认 14:00-16:00）")
    parser.add_argument("--no-cleanup", action="store_true", help="抢约完成后跳过自动取消测试预约")
    parser.add_argument("--timeout", type=float, default=10.0, help="单次 HTTP 请求超时秒数（默认 10.0）")
    parser.add_argument("--format", choices=["json", "markdown", "both"], default="both", help="控制台输出格式")
    parser.add_argument("--output-json", default="", help="将 JSON 结果写入指定文件")
    parser.add_argument("--output-md", default="", help="将 Markdown 表格报告写入指定文件")
    parser.add_argument(
        "--mock-self-test",
        action="store_true",
        help="启动本地随机端口 Mock HTTP 服务执行离线自测（不依赖后端/DB/Redis，不占用 8088 端口）",
    )
    return parser


def main() -> int:
    parser = build_parser()
    args = parser.parse_args()

    if args.concurrency <= 0 or args.requests <= 0:
        parser.error("--concurrency 与 --requests 必须为正整数")

    booking_conc = args.booking_concurrency if args.booking_concurrency > 0 else args.concurrency
    mock_server: Optional[ThreadingHTTPServer] = None

    try:
        if args.mock_self_test:
            mock_server, _, base_url = start_mock_server()
            token = login_for_token(base_url, "mock-tenant", "mock-pass", args.timeout)
            mode = "mock-self-test"
        else:
            base_url = args.base_url.rstrip("/")
            token = args.token
            mode = "live"
            if args.scenario in ("all", "booking-lock") and not token:
                if args.username and args.password:
                    token = login_for_token(base_url, args.username, args.password, args.timeout)
                else:
                    parser.error(
                        "执行 booking-lock/all 场景时请通过 --token 传入有效 JWT，"
                        "或传入 --username/--password，或仅运行 --scenario public-summary / --mock-self-test"
                    )

        report: Dict[str, Any] = {
            "mode": mode,
            "timestamp": datetime.now().strftime("%Y-%m-%d %H:%M:%S"),
            "environment": {
                "os": f"{platform.system()} {platform.release()} ({platform.machine()})",
                "python": platform.python_version(),
                "cpu_count": os.cpu_count(),
                "base_url": base_url,
            },
        }

        if args.scenario in ("all", "public-summary"):
            report["public_summary"] = run_public_summary_benchmark(
                base_url=base_url,
                concurrency=args.concurrency,
                total_requests=args.requests,
                warmup=args.warmup,
                timeout=args.timeout,
            )

        if args.scenario in ("all", "booking-lock"):
            report["booking_lock"] = run_booking_lock_benchmark(
                base_url=base_url,
                token=token,
                concurrency=booking_conc,
                house_id=args.house_id,
                visit_date=args.visit_date,
                time_slot=args.time_slot,
                timeout=args.timeout,
                cleanup_booking=not args.no_cleanup,
            )

        json_text = json.dumps(report, ensure_ascii=False, indent=2)
        md_text = render_markdown(report)

        if args.format in ("json", "both"):
            print(json_text)
        if args.format == "both":
            print("\n" + "=" * 60 + "\n")
        if args.format in ("markdown", "both"):
            print(md_text)

        if args.output_json:
            os.makedirs(os.path.dirname(os.path.abspath(args.output_json)), exist_ok=True)
            with open(args.output_json, "w", encoding="utf-8") as fp:
                fp.write(json_text + "\n")

        if args.output_md:
            os.makedirs(os.path.dirname(os.path.abspath(args.output_md)), exist_ok=True)
            with open(args.output_md, "w", encoding="utf-8") as fp:
                fp.write(md_text + "\n")

        if args.mock_self_test:
            pub = report.get("public_summary", {})
            blk = report.get("booking_lock", {})
            assert pub.get("errors") == 0, f"Mock 公开汇总自测存在错误: {pub}"
            assert pub.get("cache_hit_rate_pct") == 100.0, f"Mock 公开汇总缓存命中率异常: {pub}"
            assert blk.get("lock_invariant_passed") is True, f"Mock 并发防重锁断言失败: {blk}"

        return 0
    finally:
        if mock_server is not None:
            mock_server.shutdown()
            mock_server.server_close()


if __name__ == "__main__":
    sys.exit(main())
