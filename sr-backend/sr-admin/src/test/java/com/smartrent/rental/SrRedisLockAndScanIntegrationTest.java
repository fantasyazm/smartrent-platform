package com.smartrent.rental;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import com.smartrent.RuoYiApplication;
import com.smartrent.rental.service.SrRedisService;

/**
 * 生产级 Redis 安全机制集成测试：
 * 1. Lua 原子解锁（合法持有者释放成功 vs 非法持有者无法误删他人锁）
 * 2. 多线程高并发抢锁互斥 + Lua 精准释放
 * 3. SCAN 游标遍历与 getRedisSummary() 非阻塞统计汇总
 */
@SpringBootTest(classes = RuoYiApplication.class)
@DisplayName("Redis Lua 原子解锁与 SCAN 游标遍历集成测试")
class SrRedisLockAndScanIntegrationTest
{
    private static final Long TEST_HOUSE_ID = 9001L;
    private static final String TEST_VISIT_DATE = "2099-11-11";
    private static final String SLOT_LUA = "09:00-11:00";
    private static final String SLOT_RACE = "13:00-15:00";

    @Autowired
    private SrRedisService redisService;

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    private final List<String> cleanupKeys = new ArrayList<>();

    @AfterEach
    void tearDown()
    {
        stringRedisTemplate.delete(redisService.buildBookingLockKey(TEST_HOUSE_ID, TEST_VISIT_DATE, SLOT_LUA));
        stringRedisTemplate.delete(redisService.buildBookingLockKey(TEST_HOUSE_ID, TEST_VISIT_DATE, SLOT_RACE));
        if (!cleanupKeys.isEmpty())
        {
            stringRedisTemplate.delete(cleanupKeys);
            cleanupKeys.clear();
        }
    }

    @Test
    @DisplayName("Lua 原子解锁：合法持有者可成功释放，非法持有者无法误删他人锁")
    void shouldReleaseLockOnlyForMatchingHolderViaLuaScript()
    {
        String lockKey = redisService.buildBookingLockKey(TEST_HOUSE_ID, TEST_VISIT_DATE, SLOT_LUA);
        String ownerHolder = "tenant:102";
        String attackerHolder = "tenant:103";

        assertTrue(redisService.tryLockBookingSlot(TEST_HOUSE_ID, TEST_VISIT_DATE, SLOT_LUA, ownerHolder),
                "初始加锁应成功");
        assertEquals(ownerHolder, stringRedisTemplate.opsForValue().get(lockKey), "Redis 锁值应记录合法持有者");

        // 1. 非法持有者与空参校验 -> Lua 校验或参数护栏拒绝，锁不得被误删
        assertFalse(redisService.releaseBookingSlot(TEST_HOUSE_ID, TEST_VISIT_DATE, SLOT_LUA, attackerHolder),
                "非锁持有者不得释放他人锁");
        assertFalse(redisService.releaseBookingSlot(TEST_HOUSE_ID, TEST_VISIT_DATE, SLOT_LUA, ""),
                "空持有者标识不得释放锁");
        assertFalse(redisService.releaseBookingSlot(null, TEST_VISIT_DATE, SLOT_LUA, ownerHolder),
                "空房源 ID 不得释放锁");
        assertFalse(redisService.releaseBookingSlot(TEST_HOUSE_ID, " ", SLOT_LUA, ownerHolder),
                "空白预约日期不得释放锁");
        assertFalse(redisService.releaseBookingSlot(TEST_HOUSE_ID, TEST_VISIT_DATE, null, ownerHolder),
                "空预约时段不得释放锁");
        assertFalse(redisService.tryLockBookingSlot(null, TEST_VISIT_DATE, SLOT_LUA, ownerHolder),
                "空房源 ID 不得加锁");
        assertEquals(ownerHolder, stringRedisTemplate.opsForValue().get(lockKey),
                "非法释放失败后原锁及其持有者值必须保持不变");

        // 2. 合法持有者释放 -> Lua 校验通过并原子删除，返回 true
        assertTrue(redisService.releaseBookingSlot(TEST_HOUSE_ID, TEST_VISIT_DATE, SLOT_LUA, ownerHolder),
                "合法持有者应通过 Lua 脚本成功释放锁");
        assertFalse(Boolean.TRUE.equals(stringRedisTemplate.hasKey(lockKey)), "锁释放后 Redis 键应不存在");

        // 3. 重复释放已不存在的锁 -> 幂等返回 false
        assertFalse(redisService.releaseBookingSlot(TEST_HOUSE_ID, TEST_VISIT_DATE, SLOT_LUA, ownerHolder),
                "锁已删除时重复释放应返回 false");
    }

    @Test
    @DisplayName("20 线程并发抢锁互斥，非胜出者无法释放，仅胜出者可原子解锁")
    void shouldMaintainMutualExclusionAndOwnerOnlyUnlockUnderConcurrency() throws Exception
    {
        int threads = 20;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger winners = new AtomicInteger(0);
        AtomicReference<String> winnerHolder = new AtomicReference<>();
        List<String> losers = Collections.synchronizedList(new ArrayList<>());
        List<Future<?>> futures = new ArrayList<>();

        try
        {
            for (int i = 0; i < threads; i++)
            {
                final String holder = "tenant:" + (2000 + i);
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    try
                    {
                        start.await(5, TimeUnit.SECONDS);
                        if (redisService.tryLockBookingSlot(TEST_HOUSE_ID, TEST_VISIT_DATE, SLOT_RACE, holder))
                        {
                            winners.incrementAndGet();
                            winnerHolder.set(holder);
                        }
                        else
                        {
                            losers.add(holder);
                        }
                    }
                    catch (InterruptedException e)
                    {
                        Thread.currentThread().interrupt();
                    }
                }));
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            for (Future<?> f : futures)
            {
                f.get(5, TimeUnit.SECONDS);
            }

            assertEquals(1, winners.get(), "20 线程并发争抢同一时段必须严格仅 1 个胜出");
            assertEquals(threads - 1, losers.size(), "其余 19 个线程应全部抢锁失败");
            assertNotNull(winnerHolder.get());

            // 全部失败者依次尝试释放 -> 均必须失败且锁仍归属胜出者
            for (String loser : losers)
            {
                assertFalse(redisService.releaseBookingSlot(TEST_HOUSE_ID, TEST_VISIT_DATE, SLOT_RACE, loser),
                        "抢锁失败的持有者不得释放胜出者的锁");
            }
            String lockKey = redisService.buildBookingLockKey(TEST_HOUSE_ID, TEST_VISIT_DATE, SLOT_RACE);
            assertEquals(winnerHolder.get(), stringRedisTemplate.opsForValue().get(lockKey));

            // 胜出者释放 -> 原子解锁成功
            assertTrue(redisService.releaseBookingSlot(TEST_HOUSE_ID, TEST_VISIT_DATE, SLOT_RACE, winnerHolder.get()));
            assertFalse(Boolean.TRUE.equals(stringRedisTemplate.hasKey(lockKey)));
        }
        finally
        {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("SCAN 游标遍历可完整收集批量业务键并在 getRedisSummary 中正常统计")
    @SuppressWarnings("unchecked")
    void shouldCollectKeysViaScanCursorInRedisSummary()
    {
        String prefix = SrRedisService.KEY_HOUSE_DETAIL_PREFIX + "scan_test_";
        int total = 25;
        for (int i = 0; i < total; i++)
        {
            String key = prefix + i;
            cleanupKeys.add(key);
            stringRedisTemplate.opsForValue().set(key, "{\"houseId\":" + i + "}", Duration.ofMinutes(5));
        }

        Set<String> scanned = redisService.scanKeys(prefix + "*");
        assertEquals(total, scanned.size(), "SCAN 游标遍历应无遗漏收集全部 25 个测试键");
        for (String expectedKey : cleanupKeys)
        {
            assertTrue(scanned.contains(expectedKey), "SCAN 结果应包含键：" + expectedKey);
        }

        Map<String, Object> summary = redisService.getRedisSummary();
        assertEquals(1, summary.get("database"));
        assertEquals("SCAN", summary.get("scanMode"), "汇总结果应明确标记采用 SCAN 游标模式");
        List<Map<String, Object>> activeKeys = (List<Map<String, Object>>) summary.get("activeKeys");
        assertNotNull(activeKeys);

        long matchedCount = activeKeys.stream()
                .filter(item -> String.valueOf(item.get("key")).startsWith(prefix))
                .filter(item -> ((Number) item.get("ttlSeconds")).longValue() > 0)
                .count();
        assertEquals(total, matchedCount, "getRedisSummary 应包含全部 25 个 SCAN 测试键且 TTL > 0");
    }
}
