package com.smartrent.rental;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.annotation.Transactional;
import com.smartrent.RuoYiApplication;
import com.smartrent.rental.domain.SrHouse;
import com.smartrent.rental.service.SrRedisService;
import com.smartrent.rental.service.SrRentalService;

/**
 * 场景 1：房源列表/详情查询触发 Redis 缓存写入命中，修改房源后对应 Redis 键主动失效
 */
@SpringBootTest(classes = RuoYiApplication.class)
@DisplayName("房源 Redis 缓存读写命中与更新失效集成测试")
class SrHouseCacheIntegrationTest
{
    private static final Long TEST_HOUSE_ID = 1L;

    @Autowired
    private SrRentalService rentalService;

    @Autowired
    private SrRedisService redisService;

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    @AfterEach
    void cleanRedisCache()
    {
        // 清理测试触碰的缓存键，避免残留旧测试态数据
        redisService.evictHouse(TEST_HOUSE_ID);
    }

    @Test
    @Transactional
    @DisplayName("查询房源详情与热门房源写入 Redis 并命中缓存，修改房源后主动失效")
    void shouldPopulateHitAndEvictHouseRedisCache()
    {
        String detailKey = SrRedisService.KEY_HOUSE_DETAIL_PREFIX + TEST_HOUSE_ID;
        String hotKey = SrRedisService.KEY_HOT_HOUSES;

        // 1. 先清空相关键，确保首次查询走数据库并回填 Redis
        redisService.evictHouse(TEST_HOUSE_ID);
        assertFalse(Boolean.TRUE.equals(stringRedisTemplate.hasKey(detailKey)), "初始详情缓存应为空");
        assertFalse(Boolean.TRUE.equals(stringRedisTemplate.hasKey(hotKey)), "初始热门房源缓存应为空");

        long hitsBefore = ((Number) redisService.getRedisSummary().get("cacheHits")).longValue();

        // 2. 首次查询房源详情与热门房源列表 -> 触发 Redis 写入
        SrHouse firstDetail = rentalService.getHouseCached(TEST_HOUSE_ID, false);
        assertNotNull(firstDetail, "演示房源 1 应存在");
        assertTrue(Boolean.TRUE.equals(stringRedisTemplate.hasKey(detailKey)), "首次查询后应写入房源详情缓存");
        Long detailTtl = stringRedisTemplate.getExpire(detailKey, TimeUnit.SECONDS);
        assertNotNull(detailTtl);
        assertTrue(detailTtl > 0, "房源详情缓存应设置有效 TTL");

        List<SrHouse> firstHot = rentalService.listHotHousesCached();
        assertNotNull(firstHot);
        assertFalse(firstHot.isEmpty(), "热门房源列表不应为空");
        assertTrue(Boolean.TRUE.equals(stringRedisTemplate.hasKey(hotKey)), "首次查询热门房源后应写入 Redis");

        // 3. 再次查询 -> 应命中 Redis 缓存，cacheHits 递增 2
        SrHouse secondDetail = rentalService.getHouseCached(TEST_HOUSE_ID, false);
        List<SrHouse> secondHot = rentalService.listHotHousesCached();
        assertEquals(firstDetail.getTitle(), secondDetail.getTitle());
        assertEquals(firstHot.size(), secondHot.size());

        Map<String, Object> summaryAfterHit = redisService.getRedisSummary();
        long hitsAfter = ((Number) summaryAfterHit.get("cacheHits")).longValue();
        assertTrue(hitsAfter >= hitsBefore + 2, "二次查询应命中详情与热门列表 Redis 缓存");

        // 4. 修改房源（事务内执行，测试结束后自动回滚 DB） -> 对应详情缓存与热门缓存必须主动失效
        SrHouse patch = new SrHouse();
        patch.setHouseId(TEST_HOUSE_ID);
        patch.setRentPrice(new BigDecimal("2799.00"));
        patch.setUpdateBy("junit-test");
        int updated = rentalService.updateHouse(patch);
        assertEquals(1, updated, "房源更新应影响 1 行");

        assertFalse(Boolean.TRUE.equals(stringRedisTemplate.hasKey(detailKey)), "修改房源后详情 Redis 键应立即失效");
        assertFalse(Boolean.TRUE.equals(stringRedisTemplate.hasKey(hotKey)), "修改房源后热门房源 Redis 键应立即失效");
    }
}
