package com.smartrent.rental;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.annotation.Transactional;
import com.smartrent.RuoYiApplication;
import com.smartrent.common.exception.ServiceException;
import com.smartrent.rental.domain.SrBooking;
import com.smartrent.rental.service.SrRedisService;
import com.smartrent.rental.service.SrRentalService;

/**
 * 场景 2：看房预约 SET NX 并发防重锁（同房源同时段重复预约被拦截）及取消/驳回后自动释放锁
 */
@SpringBootTest(classes = RuoYiApplication.class)
@DisplayName("看房预约 Redis SET NX 并发防重锁与释放集成测试")
class SrBookingLockIntegrationTest
{
    private static final Long TEST_HOUSE_ID = 1L;
    private static final String TEST_VISIT_DATE = "2099-12-31";
    private static final String SLOT_CANCEL = "10:00-12:00";
    private static final String SLOT_REJECT = "14:00-16:00";
    private static final String SLOT_CONCURRENT = "16:00-18:00";

    @Autowired
    private SrRentalService rentalService;

    @Autowired
    private SrRedisService redisService;

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    @AfterEach
    void cleanupLocks()
    {
        stringRedisTemplate.delete(redisService.buildBookingLockKey(TEST_HOUSE_ID, TEST_VISIT_DATE, SLOT_CANCEL));
        stringRedisTemplate.delete(redisService.buildBookingLockKey(TEST_HOUSE_ID, TEST_VISIT_DATE, SLOT_REJECT));
        stringRedisTemplate.delete(redisService.buildBookingLockKey(TEST_HOUSE_ID, TEST_VISIT_DATE, SLOT_CONCURRENT));
        redisService.evictDashboard();
    }

    @Test
    @Transactional
    @DisplayName("同房源同时段重复预约被 SET NX 拦截，租客取消后自动释放锁允许重约")
    void shouldBlockDuplicateBookingAndReleaseOnCancel()
    {
        String lockKey = SrRedisService.KEY_BOOKING_LOCK_PREFIX + TEST_HOUSE_ID + ":" + TEST_VISIT_DATE + ":" + SLOT_CANCEL;

        SrBooking first = buildBooking(102L, "陈晓宇", "13900002001", SLOT_CANCEL);
        SrBooking created = rentalService.createBooking(first);
        assertNotNull(created.getBookingId(), "首次预约应创建成功");
        assertTrue(Boolean.TRUE.equals(stringRedisTemplate.hasKey(lockKey)), "预约成功后 Redis 锁键应存在");

        // 第二位租客抢约同一房源同一时段 -> 被 SET NX 锁拦截
        SrBooking duplicate = buildBooking(103L, "苏念", "13900002002", SLOT_CANCEL);
        ServiceException ex = assertThrows(ServiceException.class, () -> rentalService.createBooking(duplicate));
        assertTrue(ex.getMessage().contains("锁定") || ex.getMessage().contains("已"), "应返回时段已锁定提示");

        // 原租客取消预约 -> 自动释放 Redis 锁
        rentalService.cancelMyBooking(created.getBookingId(), 102L, "tenant1");
        assertFalse(Boolean.TRUE.equals(stringRedisTemplate.hasKey(lockKey)), "取消预约后 Redis 锁应自动释放");

        // 释放后另一位租客可重新预约该时段
        SrBooking rebooked = rentalService.createBooking(buildBooking(103L, "苏念", "13900002002", SLOT_CANCEL));
        assertNotNull(rebooked.getBookingId(), "锁释放后同房源同时段应允许重新预约");
    }

    @Test
    @Transactional
    @DisplayName("管理员/房东驳回预约后自动释放 Redis 锁")
    void shouldReleaseLockWhenBookingRejected()
    {
        String lockKey = SrRedisService.KEY_BOOKING_LOCK_PREFIX + TEST_HOUSE_ID + ":" + TEST_VISIT_DATE + ":" + SLOT_REJECT;

        SrBooking created = rentalService.createBooking(buildBooking(102L, "陈晓宇", "13900002001", SLOT_REJECT));
        assertTrue(Boolean.TRUE.equals(stringRedisTemplate.hasKey(lockKey)), "预约后应持有时段锁");

        rentalService.auditBooking(created.getBookingId(), "reject", "时段冲突驳回", 100L, "landlord1");
        assertFalse(Boolean.TRUE.equals(stringRedisTemplate.hasKey(lockKey)), "驳回预约后应自动释放时段锁");
    }

    @Test
    @DisplayName("多线程高并发争抢同一预约时段锁，严格保证仅 1 个线程成功")
    void shouldAllowOnlyOneWinnerUnderConcurrentLockContention() throws Exception
    {
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger winners = new AtomicInteger(0);
        List<Future<?>> futures = new ArrayList<>();

        try
        {
            for (int i = 0; i < threads; i++)
            {
                final String holder = "tenant:" + (1000 + i);
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    try
                    {
                        start.await(5, TimeUnit.SECONDS);
                        if (redisService.tryLockBookingSlot(TEST_HOUSE_ID, TEST_VISIT_DATE, SLOT_CONCURRENT, holder))
                        {
                            winners.incrementAndGet();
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
            assertEquals(1, winners.get(), "SET NX 分布式锁在高并发下必须保证仅 1 个请求抢锁成功");
        }
        finally
        {
            pool.shutdownNow();
        }
    }

    private SrBooking buildBooking(Long tenantId, String tenantName, String phone, String slot)
    {
        SrBooking b = new SrBooking();
        b.setHouseId(TEST_HOUSE_ID);
        b.setTenantId(tenantId);
        b.setTenantName(tenantName);
        b.setTenantPhone(phone);
        b.setVisitDate(TEST_VISIT_DATE);
        b.setTimeSlot(slot);
        b.setNote("JUnit 并发预约防重测试");
        return b;
    }
}
