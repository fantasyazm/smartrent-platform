package com.smartrent.rental.service;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import com.alibaba.fastjson2.JSON;
import com.smartrent.rental.domain.SrHouse;

/**
 * SmartRent 业务级 Redis 服务（独立使用 DB 1）：
 * 1. 热门房源列表与房源详情缓存（TTL + 更新主动失效）
 * 2. 看房预约时间槽防重复/并发占位分布式锁（SET key val NX EX + Lua 原子校验释放）
 * 3. 运营看板聚合统计缓存（TTL + 变更主动失效）
 * 4. 基于 SCAN 游标的非阻塞业务键观测汇总
 */
@Service
public class SrRedisService
{
    private static final Logger log = LoggerFactory.getLogger(SrRedisService.class);

    public static final String KEY_HOT_HOUSES = "sr:house:hot";
    public static final String KEY_HOUSE_DETAIL_PREFIX = "sr:house:detail:";
    public static final String KEY_BOOKING_LOCK_PREFIX = "sr:booking:lock:";
    public static final String KEY_DASHBOARD_STATS = "sr:dashboard:stats";

    private static final Duration HOT_TTL = Duration.ofMinutes(30);
    private static final Duration DETAIL_TTL = Duration.ofMinutes(30);
    private static final Duration DASHBOARD_TTL = Duration.ofMinutes(5);
    private static final Duration LOCK_TTL = Duration.ofHours(2);
    private static final long SCAN_BATCH_COUNT = 200L;
    private static final int MAX_SCAN_KEYS = 10_000;

    /**
     * 标准 Lua 原子解锁脚本：仅当锁当前值与持有者标识完全一致时才执行 DEL，防止误删他人持有的锁
     */
    private static final DefaultRedisScript<Long> RELEASE_LOCK_SCRIPT;
    static
    {
        RELEASE_LOCK_SCRIPT = new DefaultRedisScript<>();
        RELEASE_LOCK_SCRIPT.setScriptText(
                "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end");
        RELEASE_LOCK_SCRIPT.setResultType(Long.class);
    }

    private final AtomicLong cacheHits = new AtomicLong(0);
    private final AtomicLong cacheMisses = new AtomicLong(0);

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    public List<SrHouse> getHotHouses()
    {
        try
        {
            String raw = stringRedisTemplate.opsForValue().get(KEY_HOT_HOUSES);
            if (raw != null && !raw.isEmpty())
            {
                cacheHits.incrementAndGet();
                return JSON.parseArray(raw, SrHouse.class);
            }
        }
        catch (RedisConnectionFailureException e)
        {
            log.warn("Redis 连接不可用，读取热门房源缓存降级回源 PostgreSQL: {}", e.getMessage());
        }
        catch (DataAccessException e)
        {
            log.warn("Redis 访问异常，读取热门房源缓存降级回源 PostgreSQL: {}", e.getMessage());
        }
        cacheMisses.incrementAndGet();
        return null;
    }

    public void setHotHouses(List<SrHouse> list)
    {
        try
        {
            stringRedisTemplate.opsForValue().set(KEY_HOT_HOUSES, JSON.toJSONString(list), HOT_TTL);
        }
        catch (RedisConnectionFailureException e)
        {
            log.warn("Redis 连接不可用，跳过热门房源缓存回填: {}", e.getMessage());
        }
        catch (DataAccessException e)
        {
            log.warn("Redis 访问异常，跳过热门房源缓存回填: {}", e.getMessage());
        }
    }

    public SrHouse getHouseDetail(Long houseId)
    {
        try
        {
            String raw = stringRedisTemplate.opsForValue().get(KEY_HOUSE_DETAIL_PREFIX + houseId);
            if (raw != null && !raw.isEmpty())
            {
                cacheHits.incrementAndGet();
                return JSON.parseObject(raw, SrHouse.class);
            }
        }
        catch (RedisConnectionFailureException e)
        {
            log.warn("Redis 连接不可用，读取房源详情缓存(houseId={})降级回源 PostgreSQL: {}", houseId, e.getMessage());
        }
        catch (DataAccessException e)
        {
            log.warn("Redis 访问异常，读取房源详情缓存(houseId={})降级回源 PostgreSQL: {}", houseId, e.getMessage());
        }
        cacheMisses.incrementAndGet();
        return null;
    }

    public void setHouseDetail(SrHouse house)
    {
        if (house != null && house.getHouseId() != null)
        {
            try
            {
                stringRedisTemplate.opsForValue().set(KEY_HOUSE_DETAIL_PREFIX + house.getHouseId(),
                        JSON.toJSONString(house), DETAIL_TTL);
            }
            catch (RedisConnectionFailureException e)
            {
                log.warn("Redis 连接不可用，跳过房源详情缓存回填(houseId={}): {}", house.getHouseId(), e.getMessage());
            }
            catch (DataAccessException e)
            {
                log.warn("Redis 访问异常，跳过房源详情缓存回填(houseId={}): {}", house.getHouseId(), e.getMessage());
            }
        }
    }

    public void evictHouse(Long houseId)
    {
        if (houseId != null)
        {
            stringRedisTemplate.delete(KEY_HOUSE_DETAIL_PREFIX + houseId);
        }
        stringRedisTemplate.delete(KEY_HOT_HOUSES);
        evictDashboard();
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> getDashboardStats()
    {
        try
        {
            String raw = stringRedisTemplate.opsForValue().get(KEY_DASHBOARD_STATS);
            if (raw != null && !raw.isEmpty())
            {
                cacheHits.incrementAndGet();
                return JSON.parseObject(raw, Map.class);
            }
        }
        catch (RedisConnectionFailureException e)
        {
            log.warn("Redis 连接不可用，读取看板统计缓存降级回源 PostgreSQL: {}", e.getMessage());
        }
        catch (DataAccessException e)
        {
            log.warn("Redis 访问异常，读取看板统计缓存降级回源 PostgreSQL: {}", e.getMessage());
        }
        cacheMisses.incrementAndGet();
        return null;
    }

    public void setDashboardStats(Map<String, Object> stats)
    {
        try
        {
            stringRedisTemplate.opsForValue().set(KEY_DASHBOARD_STATS, JSON.toJSONString(stats), DASHBOARD_TTL);
        }
        catch (RedisConnectionFailureException e)
        {
            log.warn("Redis 连接不可用，跳过看板统计缓存回填: {}", e.getMessage());
        }
        catch (DataAccessException e)
        {
            log.warn("Redis 访问异常，跳过看板统计缓存回填: {}", e.getMessage());
        }
    }

    public void evictDashboard()
    {
        stringRedisTemplate.delete(KEY_DASHBOARD_STATS);
    }

    public String buildBookingLockKey(Long houseId, String visitDate, String timeSlot)
    {
        return KEY_BOOKING_LOCK_PREFIX + houseId + ":" + visitDate + ":" + timeSlot;
    }

    /**
     * 看房预约时段防并发/防重复分布式锁（SET key value NX EX）
     */
    public boolean tryLockBookingSlot(Long houseId, String visitDate, String timeSlot, String holder)
    {
        if (houseId == null || visitDate == null || visitDate.isBlank()
                || timeSlot == null || timeSlot.isBlank()
                || holder == null || holder.isBlank())
        {
            return false;
        }
        String key = buildBookingLockKey(houseId, visitDate, timeSlot);
        Boolean ok = stringRedisTemplate.opsForValue().setIfAbsent(key, holder, LOCK_TTL);
        return Boolean.TRUE.equals(ok);
    }

    /**
     * 基于 Lua 脚本原子校验持有者后释放预约时段锁，杜绝误删他人锁与空参误操作
     *
     * @return true 表示校验通过并成功删除；false 表示入参非法、锁不存在或归属其他持有者
     */
    public boolean releaseBookingSlot(Long houseId, String visitDate, String timeSlot, String holder)
    {
        if (houseId == null || visitDate == null || visitDate.isBlank()
                || timeSlot == null || timeSlot.isBlank()
                || holder == null || holder.isBlank())
        {
            return false;
        }
        String key = buildBookingLockKey(houseId, visitDate, timeSlot);
        Long released = stringRedisTemplate.execute(
                RELEASE_LOCK_SCRIPT, Collections.singletonList(key), holder);
        return Long.valueOf(1L).equals(released);
    }

    /**
     * 使用 Redis SCAN 游标渐进式遍历匹配键（带 10,000 上限保护），避免 KEYS 阻塞主线程与极端海量键 OOM
     */
    public Set<String> scanKeys(String pattern)
    {
        Set<String> keys = new LinkedHashSet<>();
        if (pattern == null || pattern.isBlank())
        {
            return keys;
        }
        ScanOptions options = ScanOptions.scanOptions().match(pattern).count(SCAN_BATCH_COUNT).build();
        stringRedisTemplate.execute((RedisCallback<Void>) connection -> {
            try (Cursor<byte[]> cursor = connection.keyCommands().scan(options))
            {
                while (cursor.hasNext() && keys.size() < MAX_SCAN_KEYS)
                {
                    keys.add(new String(cursor.next(), StandardCharsets.UTF_8));
                }
            }
            return null;
        });
        return keys;
    }

    /**
     * 展示当前 DB 1 中 sr:* 业务键、TTL 与命中统计（基于 SCAN 游标非阻塞采集）
     */
    public Map<String, Object> getRedisSummary()
    {
        List<Map<String, Object>> keyList = new ArrayList<>();
        boolean available = true;
        try
        {
            Set<String> keys = scanKeys("sr:*");
            if (!keys.isEmpty())
            {
                List<String> sorted = new ArrayList<>(keys);
                Collections.sort(sorted);
                for (String k : sorted)
                {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("key", k);
                    item.put("ttlSeconds", stringRedisTemplate.getExpire(k, TimeUnit.SECONDS));
                    item.put("category", k.startsWith(KEY_BOOKING_LOCK_PREFIX) ? "预约防冲突锁"
                            : k.equals(KEY_DASHBOARD_STATS) ? "看板统计缓存" : "房源缓存");
                    keyList.add(item);
                }
            }
        }
        catch (RedisConnectionFailureException e)
        {
            available = false;
            log.warn("Redis 连接不可用，返回降级态 Redis 摘要: {}", e.getMessage());
        }
        catch (DataAccessException e)
        {
            available = false;
            log.warn("Redis 访问异常，返回降级态 Redis 摘要: {}", e.getMessage());
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("database", 1);
        res.put("scanMode", "SCAN");
        res.put("available", available);
        res.put("cacheHits", cacheHits.get());
        res.put("cacheMisses", cacheMisses.get());
        res.put("activeKeys", keyList);
        return res;
    }
}
