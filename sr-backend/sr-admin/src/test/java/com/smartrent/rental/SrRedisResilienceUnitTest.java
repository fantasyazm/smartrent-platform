package com.smartrent.rental;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.Duration;
import java.util.*;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.data.redis.connection.PoolException;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.BindException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import com.smartrent.common.constant.HttpStatus;
import com.smartrent.common.core.domain.AjaxResult;
import com.smartrent.framework.web.exception.GlobalExceptionHandler;
import com.smartrent.rental.controller.PortalPublicController;
import com.smartrent.rental.domain.SrHouse;
import com.smartrent.rental.service.SrRedisService;
import com.smartrent.rental.service.SrRentalService;
import com.smartrent.web.controller.common.HealthController;

/**
 * 纯单元测试（不启动 Spring 容器、不占端口、不写数据库）：
 * 验证 Redis 断连/超时时只读缓存与缓存淘汰安全降级、熔断短路、公开接口零 SCAN 零锁键暴露、
 * 分布式锁保持严格抛错、全局异常处理器全量脱敏与 /health 探针准确返回 200/503。
 */
@DisplayName("Redis 容错降级、异常脱敏与健康检查单元测试")
class SrRedisResilienceUnitTest
{
    private SrRedisService srRedisService;
    private StringRedisTemplate stringRedisTemplate;
    private ValueOperations<String, String> valueOperations;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp()
    {
        srRedisService = new SrRedisService();
        stringRedisTemplate = mock(StringRedisTemplate.class);
        valueOperations = mock(ValueOperations.class);
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        ReflectionTestUtils.setField(srRedisService, "stringRedisTemplate", stringRedisTemplate);
    }

    @Test
    @DisplayName("只读缓存读写、缓存淘汰与 SCAN 汇总在 Redis 连接失败时安全降级且不抛异常")
    void readOnlyCacheAndEvictShouldDegradeSafelyOnRedisFailure()
    {
        RedisConnectionFailureException failure = new RedisConnectionFailureException("Unable to connect to Redis");
        when(valueOperations.get(anyString())).thenThrow(failure);
        doThrow(failure).when(valueOperations).set(anyString(), anyString(), any(Duration.class));
        when(stringRedisTemplate.delete(anyString())).thenThrow(failure);
        when(stringRedisTemplate.delete(anyCollection())).thenThrow(failure);
        when(stringRedisTemplate.execute(any(RedisCallback.class))).thenThrow(failure);

        assertNull(srRedisService.getHotHouses());
        assertTrue(srRedisService.isCircuitOpen(), "Redis 故障后应开启短时熔断避免连续阻塞");

        // 重置熔断后逐项验证淘汰方法也不会抛出异常拖垮写事务
        srRedisService.resetCircuitBreaker();
        assertDoesNotThrow(() -> srRedisService.evictHouse(1L));
        srRedisService.resetCircuitBreaker();
        assertDoesNotThrow(() -> srRedisService.evictDashboard());

        srRedisService.resetCircuitBreaker();
        assertNull(srRedisService.getHouseDetail(1L));
        srRedisService.resetCircuitBreaker();
        assertNull(srRedisService.getDashboardStats());

        SrHouse house = new SrHouse();
        house.setHouseId(1L);
        srRedisService.resetCircuitBreaker();
        assertDoesNotThrow(() -> srRedisService.setHotHouses(Collections.singletonList(house)));
        srRedisService.resetCircuitBreaker();
        assertDoesNotThrow(() -> srRedisService.setHouseDetail(house));
        srRedisService.resetCircuitBreaker();
        assertDoesNotThrow(() -> srRedisService.setDashboardStats(Collections.singletonMap("k", "v")));

        srRedisService.resetCircuitBreaker();
        Map<String, Object> summary = srRedisService.getRedisSummary();
        assertEquals(1, summary.get("database"));
        assertEquals("SCAN", summary.get("scanMode"));
        assertEquals(false, summary.get("available"));
        assertTrue(((List<?>) summary.get("activeKeys")).isEmpty());
    }

    @Test
    @DisplayName("缓存脏 JSON 反序列化失败时安全降级回源 PostgreSQL 不抛 500")
    void malformedJsonInCacheShouldDegradeSafely()
    {
        when(valueOperations.get(SrRedisService.KEY_HOT_HOUSES)).thenReturn("{broken-json");
        when(valueOperations.get(SrRedisService.KEY_HOUSE_DETAIL_PREFIX + 1L)).thenReturn("{broken-json");
        when(valueOperations.get(SrRedisService.KEY_DASHBOARD_STATS)).thenReturn("{broken-json");

        assertNull(srRedisService.getHotHouses());
        assertNull(srRedisService.getHouseDetail(1L));
        assertNull(srRedisService.getDashboardStats());
    }

    @Test
    @DisplayName("预约分布式锁加锁与 Lua 原子解锁不受熔断影响，Redis 故障时必须继续抛错")
    @SuppressWarnings("unchecked")
    void bookingLockAndUnlockMustNotSwallowRedisFailure()
    {
        RedisConnectionFailureException failure = new RedisConnectionFailureException("Unable to connect to Redis");
        when(valueOperations.get(anyString())).thenThrow(failure);
        when(valueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenThrow(failure);
        when(stringRedisTemplate.execute(any(RedisScript.class), anyList(), any())).thenThrow(failure);

        // 先触发只读缓存熔断，验证预约锁依然严格执行并抛错
        assertNull(srRedisService.getHotHouses());
        assertTrue(srRedisService.isCircuitOpen());

        assertThrows(RedisConnectionFailureException.class,
                () -> srRedisService.tryLockBookingSlot(1L, "2026-12-30", "10:00-11:00", "tenant:100:BK1"));
        assertThrows(RedisConnectionFailureException.class,
                () -> srRedisService.releaseBookingSlot(1L, "2026-12-30", "10:00-11:00", "tenant:100:BK1"));
    }

    @Test
    @DisplayName("公开 /portal/public/summary 不调用 getRedisSummary 且不向匿名用户暴露 redisKeys")
    @SuppressWarnings("unchecked")
    void publicSummaryMustNotScanOrExposeRedisKeys()
    {
        PortalPublicController controller = new PortalPublicController();
        SrRentalService rentalService = mock(SrRentalService.class);
        SrRedisService mockedRedis = mock(SrRedisService.class);
        ReflectionTestUtils.setField(controller, "rentalService", rentalService);
        ReflectionTestUtils.setField(controller, "redisService", mockedRedis);

        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("overview", Map.of("totalHouses", 10, "availableHouses", 6));
        stats.put("fromCache", true);
        when(rentalService.getDashboardStatsCached()).thenReturn(stats);
        when(mockedRedis.getRedisDatabase()).thenReturn(1);

        AjaxResult res = controller.summary();
        assertEquals(HttpStatus.SUCCESS, res.get(AjaxResult.CODE_TAG));
        Map<String, Object> data = (Map<String, Object>) res.get(AjaxResult.DATA_TAG);
        assertEquals(true, data.get("fromCache"));
        assertEquals(1, data.get("redisDatabase"));
        assertFalse(data.containsKey("redisKeys"), "公开概览不得暴露内部 Redis 键名或预约锁信息");
        verify(mockedRedis, never()).getRedisSummary();
    }

    @Test
    @DisplayName("getRedisSummary 使用 Pipeline 批量采集 TTL，避免 N+1 逐键 getExpire")
    @SuppressWarnings("unchecked")
    void redisSummaryShouldUsePipelineForTtlCollection()
    {
        SrRedisService spyService = spy(srRedisService);
        Set<String> fakeKeys = new LinkedHashSet<>(List.of("sr:dashboard:stats", "sr:house:hot"));
        doReturn(fakeKeys).when(spyService).scanKeys("sr:*");
        when(stringRedisTemplate.executePipelined(any(RedisCallback.class)))
                .thenReturn(List.of(240L, 1200L));

        Map<String, Object> summary = spyService.getRedisSummary();
        assertEquals(true, summary.get("available"));
        assertEquals(2, summary.get("totalScannedKeys"));
        assertEquals(false, summary.get("truncated"));
        List<Map<String, Object>> activeKeys = (List<Map<String, Object>>) summary.get("activeKeys");
        assertEquals(2, activeKeys.size());
        assertEquals(240L, activeKeys.get(0).get("ttlSeconds"));
        assertEquals(1200L, activeKeys.get(1).get("ttlSeconds"));
        verify(stringRedisTemplate, never()).getExpire(anyString(), any());
    }

    @Test
    @DisplayName("getRedisSummary 在键数超过 200 时通过 Top-K 精确返回字典序前 200 个键并标记 truncated")
    @SuppressWarnings("unchecked")
    void redisSummaryShouldReturnExactLexicographicalTop200WhenTruncated()
    {
        SrRedisService spyService = spy(srRedisService);
        List<String> expectedAll = new ArrayList<>();
        for (int i = 0; i < 250; i++)
        {
            expectedAll.add(String.format("sr:house:detail:%04d", i));
        }
        List<String> shuffled = new ArrayList<>(expectedAll);
        Collections.shuffle(shuffled, new Random(12345L));
        doReturn(new LinkedHashSet<>(shuffled)).when(spyService).scanKeys("sr:*");
        List<Object> fakeTtls = Collections.nCopies(200, 600L);
        when(stringRedisTemplate.executePipelined(any(RedisCallback.class))).thenReturn(fakeTtls);

        Map<String, Object> summary = spyService.getRedisSummary();
        assertEquals(true, summary.get("available"));
        assertEquals(250, summary.get("totalScannedKeys"));
        assertEquals(true, summary.get("truncated"));
        List<Map<String, Object>> activeKeys = (List<Map<String, Object>>) summary.get("activeKeys");
        assertEquals(200, activeKeys.size());
        for (int i = 0; i < 200; i++)
        {
            assertEquals(expectedAll.get(i), activeKeys.get(i).get("key"));
        }
    }

    @Test
    @DisplayName("GlobalExceptionHandler 捕获全量 Redis 异常并对未知异常严格脱敏，防止泄露 SQL 与内部堆栈")
    void globalExceptionHandlerShouldCoverRedisExceptionsAndSanitizeErrors()
    {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRequestURI()).thenReturn("/portal/booking\r\ninjected");

        AjaxResult connRes = handler.handleRedisConnectionFailureException(
                new RedisConnectionFailureException("Connection refused 10.0.0.1:6379"), request);
        assertEquals(HttpStatus.ERROR, connRes.get(AjaxResult.CODE_TAG));
        assertTrue(String.valueOf(connRes.get(AjaxResult.MSG_TAG)).contains("缓存服务暂不可用"));
        assertFalse(String.valueOf(connRes.get(AjaxResult.MSG_TAG)).contains("10.0.0.1"));

        for (Exception redisEx : List.of(
                new QueryTimeoutException("Redis command timed out"),
                new PoolException("Could not get a resource from the pool"),
                new RedisSystemException("ERR OOM command not allowed", new RuntimeException("oom"))))
        {
            AjaxResult r = handler.handleRedisAccessException(redisEx, request);
            assertEquals(HttpStatus.ERROR, r.get(AjaxResult.CODE_TAG));
            assertTrue(String.valueOf(r.get(AjaxResult.MSG_TAG)).contains("缓存服务暂不可用"));
            assertFalse(String.valueOf(r.get(AjaxResult.MSG_TAG)).contains("OOM"));
        }

        // 兜底运行时异常与系统异常绝不回传敏感 SQL/内部信息
        AjaxResult rtRes = handler.handleRuntimeException(
                new RuntimeException("ERROR: duplicate key value violates unique constraint uk_secret_sql"), request);
        assertEquals("系统处理异常，请稍后重试", rtRes.get(AjaxResult.MSG_TAG));
        assertFalse(String.valueOf(rtRes.get(AjaxResult.MSG_TAG)).contains("uk_secret_sql"));

        AjaxResult sysRes = handler.handleException(
                new Exception("JDBC url=jdbc:postgresql://internal-db:5432/smartrent"), request);
        assertEquals("系统繁忙，请稍后重试", sysRes.get(AjaxResult.MSG_TAG));
        assertFalse(String.valueOf(sysRes.get(AjaxResult.MSG_TAG)).contains("internal-db"));

        // 空指针边界防御：requiredType 为 null、BindException 无错误项
        MethodArgumentTypeMismatchException mismatch = new MethodArgumentTypeMismatchException(
                "abc", null, "houseId", null, new IllegalArgumentException("bad"));
        AjaxResult mismatchRes = handler.handleMethodArgumentTypeMismatchException(mismatch, request);
        assertEquals(HttpStatus.BAD_REQUEST, mismatchRes.get(AjaxResult.CODE_TAG));
        assertFalse(String.valueOf(mismatchRes.get(AjaxResult.MSG_TAG)).contains("java.lang"));

        BindException emptyBind = new BindException(new BeanPropertyBindingResult(new Object(), "target"));
        AjaxResult bindRes = handler.handleBindException(emptyBind);
        assertEquals(HttpStatus.BAD_REQUEST, bindRes.get(AjaxResult.CODE_TAG));
        assertEquals("请求参数校验失败", bindRes.get(AjaxResult.MSG_TAG));
    }

    @Test
    @DisplayName("/health 轻量探针在 PG 与 Redis 均健康时返回 HTTP 200，任一故障时返回 HTTP 503 且脱敏")
    @SuppressWarnings("unchecked")
    void healthEndpointShouldReturn200WhenHealthyAnd503WhenDependencyDown()
    {
        HealthController controller = new HealthController();
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ReflectionTestUtils.setField(controller, "jdbcTemplate", jdbcTemplate);
        ReflectionTestUtils.setField(controller, "stringRedisTemplate", redisTemplate);

        // 全部健康 -> 200 UP
        when(jdbcTemplate.queryForObject("SELECT 1", Integer.class)).thenReturn(1);
        when(redisTemplate.execute(any(RedisCallback.class))).thenReturn("PONG");
        ResponseEntity<Map<String, Object>> ok = controller.health();
        assertEquals(200, ok.getStatusCode().value());
        assertEquals("UP", ok.getBody().get("status"));
        assertEquals("UP", ok.getBody().get("postgres"));
        assertEquals("UP", ok.getBody().get("redis"));

        // Redis 故障 -> 503 DOWN
        when(redisTemplate.execute(any(RedisCallback.class)))
                .thenThrow(new RedisConnectionFailureException("Connection refused internal-redis:6379"));
        ResponseEntity<Map<String, Object>> redisDown = controller.health();
        assertEquals(503, redisDown.getStatusCode().value());
        assertEquals("DOWN", redisDown.getBody().get("status"));
        assertEquals("UP", redisDown.getBody().get("postgres"));
        assertEquals("DOWN", redisDown.getBody().get("redis"));
        assertFalse(redisDown.getBody().toString().contains("internal-redis"));

        // PostgreSQL 故障 -> 503 DOWN
        when(jdbcTemplate.queryForObject("SELECT 1", Integer.class))
                .thenThrow(new RuntimeException("FATAL: password authentication failed"));
        when(redisTemplate.execute(any(RedisCallback.class))).thenReturn("PONG");
        ResponseEntity<Map<String, Object>> pgDown = controller.health();
        assertEquals(503, pgDown.getStatusCode().value());
        assertEquals("DOWN", pgDown.getBody().get("status"));
        assertEquals("DOWN", pgDown.getBody().get("postgres"));
        assertEquals("UP", pgDown.getBody().get("redis"));
        assertFalse(pgDown.getBody().toString().contains("password"));
    }
}
