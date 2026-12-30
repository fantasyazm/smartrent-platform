package com.smartrent.rental.service;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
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

    private <T> T readCachedValue(String key, String sceneLabel, Function<String, T> parser)
    {
        if (isCircuitOpen())
        {
            cacheMisses.incrementAndGet();
            return null;
        }
        try
        {
            String raw = stringRedisTemplate.opsForValue().get(key);
            if (raw != null && !raw.isEmpty())
            {
                T parsed = parser.apply(raw);
                if (parsed != null)
                {
                    cacheHits.incrementAndGet();
                    return parsed;
                }
            }
        }
        catch (JSONException e)
        {
            log.warn("{}缓存反序列化失败，降级回源 PostgreSQL: {}", sceneLabel, e.getMessage());
        }
        catch (RedisConnectionFailureException e)
        {
            tripCircuitBreaker();
            log.warn("Redis 连接不可用，读取{}缓存降级回源 PostgreSQL: {}", sceneLabel, e.getMessage());
        }
        catch (DataAccessException e)
        {
            tripCircuitBreaker();
            log.warn("Redis 访问异常，读取{}缓存降级回源 PostgreSQL: {}", sceneLabel, e.getMessage());
        }
        cacheMisses.incrementAndGet();
        return null;
    }

    private void runCacheMutation(String actionDesc, boolean warnOnOpenCircuit, Runnable action)
    {
        if (isCircuitOpen())
        {
            if (warnOnOpenCircuit)
            {
                log.warn("Redis 短时熔断生效，跳过{}", actionDesc);
            }
            return;
        }
        try
        {
            action.run();
        }
        catch (RedisConnectionFailureException e)
        {
            tripCircuitBreaker();
            log.warn("Redis 连接不可用，跳过{}: {}", actionDesc, e.getMessage());
        }
        catch (DataAccessException e)
        {
            tripCircuitBreaker();
            log.warn("Redis 访问异常，跳过{}: {}", actionDesc, e.getMessage());
        }
    }

    public List<SrHouse> getHotHouses()
    {
        return readCachedValue(KEY_HOT_HOUSES, "热门房源", raw -> JSON.parseArray(raw, SrHouse.class));
    }

    public void setHotHouses(List<SrHouse> list)
    {
        runCacheMutation("热门房源缓存回填", false,
                () -> stringRedisTemplate.opsForValue().set(KEY_HOT_HOUSES, JSON.toJSONString(list), HOT_TTL));
    }

    public SrHouse getHouseDetail(Long houseId)
    {
        if (houseId == null)
        {
            return null;
        }
        return readCachedValue(KEY_HOUSE_DETAIL_PREFIX + houseId,
                "房源详情(houseId=" + houseId + ")", raw -> JSON.parseObject(raw, SrHouse.class));
    }

    public void setHouseDetail(SrHouse house)
    {
        if (house == null || house.getHouseId() == null)
        {
            return;
        }
        runCacheMutation("房源详情缓存回填(houseId=" + house.getHouseId() + ")", false,
                () -> stringRedisTemplate.opsForValue().set(
                        KEY_HOUSE_DETAIL_PREFIX + house.getHouseId(), JSON.toJSONString(house), DETAIL_TTL));
    }

    /**
     * 主动淘汰房源与看板缓存：捕获 Redis 异常并降级告警，严禁因缓存故障拖垮数据库写事务
     */
    public void evictHouse(Long houseId)
    {
        runCacheMutation("房源缓存淘汰(houseId=" + houseId + ")以保护写事务", true, () -> {
            List<String> keysToDelete = new ArrayList<>(3);
            if (houseId != null)
            {
                keysToDelete.add(KEY_HOUSE_DETAIL_PREFIX + houseId);
            }
            keysToDelete.add(KEY_HOT_HOUSES);
            keysToDelete.add(KEY_DASHBOARD_STATS);
            stringRedisTemplate.delete(keysToDelete);
        });
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> getDashboardStats()
    {
        return readCachedValue(KEY_DASHBOARD_STATS, "看板统计", raw -> JSON.parseObject(raw, Map.class));
    }

    public void setDashboardStats(Map<String, Object> stats)
    {
        runCacheMutation("看板统计缓存回填", false,
                () -> stringRedisTemplate.opsForValue().set(KEY_DASHBOARD_STATS, JSON.toJSONString(stats), DASHBOARD_TTL));
    }

    /**
     * 主动淘汰看板统计缓存：捕获 Redis 异常并降级告警，严禁因缓存故障拖垮数据库写事务
     */
    public void evictDashboard()
    {
        runCacheMutation("看板缓存淘汰以保护写事务", true, () -> stringRedisTemplate.delete(KEY_DASHBOARD_STATS));
    }

    private static boolean isInvalidBookingLockArgs(Long houseId, String visitDate, String timeSlot, String holder)
    {
        return houseId == null || visitDate == null || visitDate.isBlank()
                || timeSlot == null || timeSlot.isBlank()
                || holder == null || holder.isBlank();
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
        if (isInvalidBookingLockArgs(houseId, visitDate, timeSlot, holder))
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
        if (isInvalidBookingLockArgs(houseId, visitDate, timeSlot, holder))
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

    private static List<String> selectTopSortedKeys(Set<String> keys, int limit)
    {
        if (keys.size() <= limit)
        {
            List<String> sorted = new ArrayList<>(keys);
            Collections.sort(sorted);
            return sorted;
        }
        // 使用容量 limit 的最大堆以 O(N log K) 选出字典序最小的前 K 个键，避免全量 O(N log N) 排序
        PriorityQueue<String> maxHeap = new PriorityQueue<>(limit + 1, Comparator.reverseOrder());
        for (String k : keys)
        {
            if (maxHeap.size() < limit)
            {
                maxHeap.offer(k);
            }
            else if (k.compareTo(maxHeap.peek()) < 0)
            {
                maxHeap.poll();
                maxHeap.offer(k);
            }
        }
        List<String> top = new ArrayList<>(maxHeap);
        Collections.sort(top);
        return top;
    }

    /**
     * 展示当前业务库中 sr:* 业务键、TTL 与命中统计（供已授权管理看板使用）：
     * 使用 SCAN 游标 + Top-K 选择 + Pipeline 单次批量获取 TTL，并设置展示上限消除 N+1 RTT 放大。
     */
    public Map<String, Object> getRedisSummary()
    {
        List<Map<String, Object>> keyList = Collections.emptyList();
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
                    truncated = totalScannedKeys >= MAX_SCAN_KEYS || totalScannedKeys > MAX_SUMMARY_KEYS;
                    List<String> displayKeys = selectTopSortedKeys(keys, MAX_SUMMARY_KEYS);

                    List<Object> ttlResults = stringRedisTemplate.executePipelined((RedisCallback<Object>) connection -> {
                        for (String k : displayKeys)
                        {
                            connection.keyCommands().ttl(k.getBytes(StandardCharsets.UTF_8));
                        }
                        return null;
                    });

                    keyList = new ArrayList<>(displayKeys.size());
                    for (int i = 0; i < displayKeys.size(); i++)
                    {
                        String k = displayKeys.get(i);
                        long ttlSeconds = -2L;
                        if (ttlResults != null && i < ttlResults.size() && ttlResults.get(i) instanceof Number num)
                        {
                            ttlSeconds = num.longValue();
                        }
                        Map<String, Object> item = new LinkedHashMap<>(4);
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

        Map<String, Object> res = new LinkedHashMap<>(12);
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
