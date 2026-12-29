package com.smartrent.rental.service;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONException;
import com.smartrent.rental.domain.SrHouse;

/**
 * SmartRent 业务级 Redis 服务（独立使用配置库索引，默认 DB 1）：
 * 1. 热门房源列表与房源详情缓存（TTL + 更新主动失效 + 故障短时熔断降级）
 * 2. 看房预约时间槽防重复/并发占位分布式锁（SET key val NX EX + Lua 原子校验释放，严格抛错不降级）
 * 3. 运营看板聚合统计缓存（TTL + 变更主动失效 + 异常降级不拖垮写事务）
 * 4. 基于 SCAN 游标 + Pipeline 批量 TTL 的非阻塞业务键观测汇总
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
    private static final int MAX_SUMMARY_KEYS = 200;
    private static final long CIRCUIT_OPEN_DURATION_MS = 5_000L;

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

    /**
     * 短时熔断截止时间戳（仅作用于只读缓存读写、淘汰与观测降级；分布式锁始终严格访问 Redis）
     */
    private volatile long circuitOpenUntilEpochMs = 0L;

    @Value("${spring.data.redis.database:1}")
    private int redisDatabase = 1;

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    public int getRedisDatabase()
    {
        return redisDatabase;
    }

    public boolean isCircuitOpen()
    {
        return System.currentTimeMillis() < circuitOpenUntilEpochMs;
    }

    public void resetCircuitBreaker()
    {
        circuitOpenUntilEpochMs = 0L;
    }

    private void tripCircuitBreaker()
    {
        circuitOpenUntilEpochMs = System.currentTimeMillis() + CIRCUIT_OPEN_DURATION_MS;
    }

    public List<SrHouse> getHotHouses()
    {
        if (isCircuitOpen())
        {
            cacheMisses.incrementAndGet();
            return null;
        }
        try
        {
            String raw = stringRedisTemplate.opsForValue().get(KEY_HOT_HOUSES);
            if (raw != null && !raw.isEmpty())
            {
                List<SrHouse> parsed = JSON.parseArray(raw, SrHouse.class);
                if (parsed != null)
                {
                    cacheHits.incrementAndGet();
                    return parsed;
                }
            }
        }
        catch (JSONException e)
        {
            log.warn("热门房源缓存反序列化失败，降级回源 PostgreSQL: {}", e.getMessage());
        }
        catch (RedisConnectionFailureException e)
        {
            tripCircuitBreaker();
            log.warn("Redis 连接不可用，读取热门房源缓存降级回源 PostgreSQL: {}", e.getMessage());
        }
        catch (DataAccessException e)
        {
            tripCircuitBreaker();
            log.warn("Redis 访问异常，读取热门房源缓存降级回源 PostgreSQL: {}", e.getMessage());
        }
        cacheMisses.incrementAndGet();
        return null;
    }

    public void setHotHouses(List<SrHouse> list)
    {
        if (isCircuitOpen())
        {
            return;
        }
        try
        {
            stringRedisTemplate.opsForValue().set(KEY_HOT_HOUSES, JSON.toJSONString(list), HOT_TTL);
        }
        catch (RedisConnectionFailureException e)
        {
            tripCircuitBreaker();
            log.warn("Redis 连接不可用，跳过热门房源缓存回填: {}", e.getMessage());
        }
        catch (DataAccessException e)
        {
            tripCircuitBreaker();
            log.warn("Redis 访问异常，跳过热门房源缓存回填: {}", e.getMessage());
        }
    }

    public SrHouse getHouseDetail(Long houseId)
    {
        if (houseId == null)
        {
            return null;
        }
        if (isCircuitOpen())
        {
            cacheMisses.incrementAndGet();
            return null;
        }
        try
        {
            String raw = stringRedisTemplate.opsForValue().get(KEY_HOUSE_DETAIL_PREFIX + houseId);
            if (raw != null && !raw.isEmpty())
            {
                SrHouse parsed = JSON.parseObject(raw, SrHouse.class);
                if (parsed != null)
                {
                    cacheHits.incrementAndGet();
                    return parsed;
                }
            }
        }
        catch (JSONException e)
        {
            log.warn("房源详情缓存(houseId={})反序列化失败，降级回源 PostgreSQL: {}", houseId, e.getMessage());
        }
        catch (RedisConnectionFailureException e)
        {
            tripCircuitBreaker();
            log.warn("Redis 连接不可用，读取房源详情缓存(houseId={})降级回源 PostgreSQL: {}", houseId, e.getMessage());
        }
        catch (DataAccessException e)
        {
            tripCircuitBreaker();
            log.warn("Redis 访问异常，读取房源详情缓存(houseId={})降级回源 PostgreSQL: {}", houseId, e.getMessage());
        }
        cacheMisses.incrementAndGet();
        return null;
    }

    public void setHouseDetail(SrHouse house)
    {
        if (house == null || house.getHouseId() == null || isCircuitOpen())
        {
            return;
        }
        try
        {
            stringRedisTemplate.opsForValue().set(KEY_HOUSE_DETAIL_PREFIX + house.getHouseId(),
                    JSON.toJSONString(house), DETAIL_TTL);
        }
        catch (RedisConnectionFailureException e)
        {
            tripCircuitBreaker();
            log.warn("Redis 连接不可用，跳过房源详情缓存回填(houseId={}): {}", house.getHouseId(), e.getMessage());
        }
        catch (DataAccessException e)
        {
            tripCircuitBreaker();
            log.warn("Redis 访问异常，跳过房源详情缓存回填(houseId={}): {}", house.getHouseId(), e.getMessage());
        }
    }

    /**
     * 主动淘汰房源与看板缓存：捕获 Redis 异常并降级告警，严禁因缓存故障拖垮数据库写事务
     */
    public void evictHouse(Long houseId)
    {
        if (isCircuitOpen())
        {
            log.warn("Redis 短时熔断生效，跳过房源缓存淘汰(houseId={})", houseId);
            return;
        }
        List<String> keysToDelete = new ArrayList<>(3);
        if (houseId != null)
        {
            keysToDelete.add(KEY_HOUSE_DETAIL_PREFIX + houseId);
        }
        keysToDelete.add(KEY_HOT_HOUSES);
        keysToDelete.add(KEY_DASHBOARD_STATS);
        try
        {
            stringRedisTemplate.delete(keysToDelete);
        }
        catch (RedisConnectionFailureException e)
        {
            tripCircuitBreaker();
            log.warn("Redis 连接不可用，跳过房源缓存淘汰(houseId={})以保护写事务: {}", houseId, e.getMessage());
        }
        catch (DataAccessException e)
        {
            tripCircuitBreaker();
            log.warn("Redis 访问异常，跳过房源缓存淘汰(houseId={})以保护写事务: {}", houseId, e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> getDashboardStats()
    {
        if (isCircuitOpen())
        {
            cacheMisses.incrementAndGet();
            return null;
        }
        try
        {
            String raw = stringRedisTemplate.opsForValue().get(KEY_DASHBOARD_STATS);
            if (raw != null && !raw.isEmpty())
            {
                Map<String, Object> parsed = JSON.parseObject(raw, Map.class);
                if (parsed != null)
                {
                    cacheHits.incrementAndGet();
                    return parsed;
                }
            }
        }
        catch (JSONException e)
        {
            log.warn("看板统计缓存反序列化失败，降级回源 PostgreSQL: {}", e.getMessage());
        }
        catch (RedisConnectionFailureException e)
        {
            tripCircuitBreaker();
            log.warn("Redis 连接不可用，读取看板统计缓存降级回源 PostgreSQL: {}", e.getMessage());
        }
        catch (DataAccessException e)
        {
            tripCircuitBreaker();
            log.warn("Redis 访问异常，读取看板统计缓存降级回源 PostgreSQL: {}", e.getMessage());
        }
        cacheMisses.incrementAndGet();
        return null;
    }

    public void setDashboardStats(Map<String, Object> stats)
    {
        if (isCircuitOpen())
        {
            return;
        }
        try
        {
            stringRedisTemplate.opsForValue().set(KEY_DASHBOARD_STATS, JSON.toJSONString(stats), DASHBOARD_TTL);
        }
        catch (RedisConnectionFailureException e)
        {
            tripCircuitBreaker();
            log.warn("Redis 连接不可用，跳过看板统计缓存回填: {}", e.getMessage());
        }
        catch (DataAccessException e)
        {
            tripCircuitBreaker();
            log.warn("Redis 访问异常，跳过看板统计缓存回填: {}", e.getMessage());
        }
    }

    /**
     * 主动淘汰看板统计缓存：捕获 Redis 异常并降级告警，严禁因缓存故障拖垮数据库写事务
     */
    public void evictDashboard()
    {
        if (isCircuitOpen())
        {
            log.warn("Redis 短时熔断生效，跳过看板缓存淘汰");
            return;
        }
        try
        {
            stringRedisTemplate.delete(KEY_DASHBOARD_STATS);
        }
        catch (RedisConnectionFailureException e)
        {
            tripCircuitBreaker();
            log.warn("Redis 连接不可用，跳过看板缓存淘汰以保护写事务: {}", e.getMessage());
        }
        catch (DataAccessException e)
        {
            tripCircuitBreaker();
            log.warn("Redis 访问异常，跳过看板缓存淘汰以保护写事务: {}", e.getMessage());
        }
    }

    public String buildBookingLockKey(Long houseId, String visitDate, String timeSlot)
    {
        return KEY_BOOKING_LOCK_PREFIX + houseId + ":" + visitDate + ":" + timeSlot;
    }

    /**
     * 看房预约时段防并发/防重复分布式锁（SET key value NX EX，严格抛错不降级）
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
     * 基于 Lua 脚本原子校验持有者后释放预约时段锁，杜绝误删他人锁与空参误操作（严格抛错不降级）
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
     * 展示当前业务库中 sr:* 业务键、TTL 与命中统计（供已授权管理看板使用）：
     * 使用 SCAN 游标 + Pipeline 单次批量获取 TTL，并设置展示上限消除 N+1 RTT 放大。
     */
    public Map<String, Object> getRedisSummary()
    {
        List<Map<String, Object>> keyList = new ArrayList<>();
        boolean available = true;
        int totalScannedKeys = 0;
        boolean truncated = false;

        if (isCircuitOpen())
        {
            available = false;
        }
        else
        {
            try
            {
                Set<String> keys = scanKeys("sr:*");
                totalScannedKeys = keys.size();
                if (!keys.isEmpty())
                {
                    List<String> sorted = new ArrayList<>(keys);
                    Collections.sort(sorted);
                    truncated = totalScannedKeys >= MAX_SCAN_KEYS || sorted.size() > MAX_SUMMARY_KEYS;
                    List<String> displayKeys = sorted.size() > MAX_SUMMARY_KEYS
                            ? sorted.subList(0, MAX_SUMMARY_KEYS)
                            : sorted;

                    List<Object> ttlResults = stringRedisTemplate.executePipelined((RedisCallback<Object>) connection -> {
                        for (String k : displayKeys)
                        {
                            connection.keyCommands().ttl(k.getBytes(StandardCharsets.UTF_8));
                        }
                        return null;
                    });

                    for (int i = 0; i < displayKeys.size(); i++)
                    {
                        String k = displayKeys.get(i);
                        long ttlSeconds = -2L;
                        if (ttlResults != null && i < ttlResults.size() && ttlResults.get(i) instanceof Number num)
                        {
                            ttlSeconds = num.longValue();
                        }
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("key", k);
                        item.put("ttlSeconds", ttlSeconds);
                        item.put("category", k.startsWith(KEY_BOOKING_LOCK_PREFIX) ? "预约防冲突锁"
                                : k.equals(KEY_DASHBOARD_STATS) ? "看板统计缓存" : "房源缓存");
                        keyList.add(item);
                    }
                }
            }
            catch (RedisConnectionFailureException e)
            {
                available = false;
                tripCircuitBreaker();
                log.warn("Redis 连接不可用，返回降级态 Redis 摘要: {}", e.getMessage());
            }
            catch (DataAccessException e)
            {
                available = false;
                tripCircuitBreaker();
                log.warn("Redis 访问异常，返回降级态 Redis 摘要: {}", e.getMessage());
            }
        }

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("database", redisDatabase);
        res.put("scanMode", "SCAN");
        res.put("available", available);
        res.put("cacheHits", cacheHits.get());
        res.put("cacheMisses", cacheMisses.get());
        res.put("totalScannedKeys", totalScannedKeys);
        res.put("truncated", truncated);
        res.put("activeKeys", keyList);
        return res;
    }
}
