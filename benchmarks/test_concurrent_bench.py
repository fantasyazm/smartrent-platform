#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""
benchmarks/concurrent_bench.py 离线 Mock 回归测试（零外部依赖，仅使用随机本地端口，绝不触碰 8088）：
1. 正常并发抢约：1 次成功 + (N-1) 次锁拦截 + 0 故障 -> lock_invariant_passed=True
2. 后端故障伪装 code=500（非锁冲突文案）：必须归入 errors 而非 blocked -> lock_invariant_passed=False
3. 后端返回 HTTP 503：必须归入 errors 而非 blocked -> lock_invariant_passed=False
4. 失败请求耗时真实记录且不混入成功延迟与 QPS（避免 0ms 拉低均值/虚高 QPS）
5. BrokenBarrierError 优雅捕获不崩溃，计入 errors 且 lock_invariant_passed=False
6. Mock 取消接口按 bookingId 精准释放，不误清其他预约时段
"""

import threading
import unittest

from concurrent_bench import (
    http_json_request,
    is_booking_lock_rejection,
    login_for_token,
    run_booking_lock_benchmark,
    run_public_summary_benchmark,
    start_mock_server,
)


class ConcurrentBenchRegressionTest(unittest.TestCase):
    def test_is_booking_lock_rejection_strict_classification(self) -> None:
        self.assertTrue(is_booking_lock_rejection(200, 500, "该房源 2099-12-30 14:00-16:00 时段已被抢约锁定，请更换时段"))
        self.assertTrue(is_booking_lock_rejection(200, 500, "该看房时段已被预约，请更换其他时间段"))
        self.assertTrue(is_booking_lock_rejection(409, 409, "conflict"))

        # Redis/DB/系统故障绝不可被误判为“锁拦截”
        self.assertFalse(is_booking_lock_rejection(200, 500, "缓存服务暂不可用，请稍后重试或联系管理员检查 Redis 服务"))
        self.assertFalse(is_booking_lock_rejection(200, 500, "系统处理异常，请稍后重试"))
        self.assertFalse(is_booking_lock_rejection(200, 500, ""))
        self.assertFalse(is_booking_lock_rejection(503, 503, "认证缓存服务暂不可用"))
        self.assertFalse(is_booking_lock_rejection(500, 500, "Internal Server Error"))

    def test_normal_booking_lock_passes_and_cleans_only_target_booking(self) -> None:
        server, _, base_url = start_mock_server(fault_mode="none")
        try:
            token = login_for_token(base_url, "mock-tenant", "mock-pass", 5.0)
            # 先占一个无关时段，校验清理不会误删其他槽位
            st, body, _ = http_json_request(
                base_url,
                "POST",
                "/portal/user/bookings",
                headers={"Authorization": f"Bearer {token}"},
                payload={"houseId": 2, "visitDate": "2099-12-31", "timeSlot": "09:00-11:00"},
                timeout=5.0,
            )
            self.assertEqual(st, 200)
            self.assertEqual(body.get("code"), 200)

            res = run_booking_lock_benchmark(
                base_url=base_url,
                token=token,
                concurrency=8,
                house_id=1,
                visit_date="2099-12-30",
                time_slot="14:00-16:00",
                timeout=5.0,
                cleanup_booking=True,
            )
            self.assertTrue(res["lock_invariant_passed"])
            self.assertEqual(res["succeeded"], 1)
            self.assertEqual(res["blocked"], 7)
            self.assertEqual(res["errors"], 0)
            self.assertEqual(res["valid_samples"], 8)

            # 校验无关时段 2:2099-12-31:09:00-11:00 仍然被占用（未被误 clear）
            st2, body2, _ = http_json_request(
                base_url,
                "POST",
                "/portal/user/bookings",
                headers={"Authorization": f"Bearer {token}"},
                payload={"houseId": 2, "visitDate": "2099-12-31", "timeSlot": "09:00-11:00"},
                timeout=5.0,
            )
            self.assertEqual(st2, 200)
            self.assertEqual(body2.get("code"), 500)
            self.assertIn("锁定", body2.get("msg", ""))
        finally:
            server.shutdown()
            server.server_close()

    def test_backend_500_fault_is_not_misclassified_as_lock_pass(self) -> None:
        server, _, base_url = start_mock_server(fault_mode="backend_500_after_first")
        try:
            token = login_for_token(base_url, "mock-tenant", "mock-pass", 5.0)
            res = run_booking_lock_benchmark(
                base_url=base_url,
                token=token,
                concurrency=6,
                house_id=1,
                visit_date="2099-12-30",
                time_slot="14:00-16:00",
                timeout=5.0,
                cleanup_booking=True,
            )
            self.assertFalse(res["lock_invariant_passed"], "后端 500 故障不得被误判为 PASS")
            self.assertEqual(res["succeeded"], 1)
            self.assertEqual(res["blocked"], 0)
            self.assertEqual(res["errors"], 5)
            self.assertEqual(res["valid_samples"], 1)
            self.assertGreater(res["error_latency_avg_ms"], 0.0)
        finally:
            server.shutdown()
            server.server_close()

    def test_backend_503_fault_and_error_latency_separation(self) -> None:
        server, _, base_url = start_mock_server(fault_mode="summary_503")
        try:
            pub = run_public_summary_benchmark(
                base_url=base_url,
                concurrency=4,
                total_requests=8,
                warmup=2,
                timeout=5.0,
            )
            self.assertEqual(pub["succeeded"], 0)
            self.assertEqual(pub["errors"], 8)
            self.assertEqual(pub["valid_samples"], 0)
            self.assertEqual(pub["qps"], 0.0, "全失败场景有效 QPS 应为 0，不得虚高")
            self.assertGreater(pub["error_latency_avg_ms"], 0.0, "失败耗时应为真实耗时而非 0ms")
        finally:
            server.shutdown()
            server.server_close()

    def test_broken_barrier_does_not_crash_benchmark(self) -> None:
        server, _, base_url = start_mock_server(fault_mode="none")
        try:
            token = login_for_token(base_url, "mock-tenant", "mock-pass", 5.0)
            broken_barrier = threading.Barrier(4)
            broken_barrier.abort()

            res = run_booking_lock_benchmark(
                base_url=base_url,
                token=token,
                concurrency=4,
                house_id=1,
                visit_date="2099-12-30",
                time_slot="14:00-16:00",
                timeout=5.0,
                cleanup_booking=False,
                barrier=broken_barrier,
            )
            self.assertFalse(res["lock_invariant_passed"])
            self.assertEqual(res["succeeded"], 0)
            self.assertEqual(res["blocked"], 0)
            self.assertEqual(res["errors"], 4)
            self.assertTrue(any("BrokenBarrierError" in k for k in res["error_reasons"]))
        finally:
            server.shutdown()
            server.server_close()


if __name__ == "__main__":
    unittest.main(verbosity=2)
