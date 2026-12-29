package com.smartrent.rental;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.test.util.ReflectionTestUtils;
import com.smartrent.common.constant.HttpStatus;
import com.smartrent.common.core.domain.AjaxResult;
import com.smartrent.framework.web.exception.GlobalExceptionHandler;
import com.smartrent.rental.domain.SrHouse;
import com.smartrent.rental.service.SrRedisService;

/**
 * 纯单元测试（不启动 Spring 容器、不占端口、不写数据库）：
 * 验证 Redis 断连时只读缓存降级返回 null/安全值，分布式锁与 Lua 原子解锁保持严格抛错，全局异常处理器返回友好中文提示。
 */
@DisplayName("Redis 容错降级与锁安全边界单元测试")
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
    @DisplayName("只读缓存读写与 SCAN 汇总在 Redis 连接失败时安全降级回源且不抛异常")
    void readOnlyCacheShouldDegradeSafelyOnRedisFailure()
    {
        RedisConnectionFailureException failure = new RedisConnectionFailureException("Unable to connect to Redis");
        when(valueOperations.get(anyString())).thenThrow(failure);
        doThrow(failure).when(valueOperations).set(anyString(), anyString(), any(Duration.class));
        when(stringRedisTemplate.execute(any(RedisCallback.class))).thenThrow(failure);

        assertNull(srRedisService.getHotHouses());
        assertNull(srRedisService.getHouseDetail(1L));
        assertNull(srRedisService.getDashboardStats());

        SrHouse house = new SrHouse();
        house.setHouseId(1L);
        assertDoesNotThrow(() -> srRedisService.setHotHouses(Collections.singletonList(house)));
        assertDoesNotThrow(() -> srRedisService.setHouseDetail(house));
        assertDoesNotThrow(() -> srRedisService.setDashboardStats(Collections.singletonMap("k", "v")));

        Map<String, Object> summary = srRedisService.getRedisSummary();
        assertEquals(1, summary.get("database"));
        assertEquals("SCAN", summary.get("scanMode"));
        assertEquals(false, summary.get("available"));
        assertTrue(((List<?>) summary.get("activeKeys")).isEmpty());
    }

    @Test
    @DisplayName("预约分布式锁加锁与 Lua 原子解锁在 Redis 连接失败时必须继续抛错，不得弱化并发防重校验")
    @SuppressWarnings("unchecked")
    void bookingLockAndUnlockMustNotSwallowRedisFailure()
    {
        RedisConnectionFailureException failure = new RedisConnectionFailureException("Unable to connect to Redis");
        when(valueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenThrow(failure);
        when(stringRedisTemplate.execute(any(RedisScript.class), anyList(), any())).thenThrow(failure);

        assertThrows(RedisConnectionFailureException.class,
                () -> srRedisService.tryLockBookingSlot(1L, "2026-12-30", "10:00-11:00", "tenant:100"));
        assertThrows(RedisConnectionFailureException.class,
                () -> srRedisService.releaseBookingSlot(1L, "2026-12-30", "10:00-11:00", "tenant:100"));
    }

    @Test
    @DisplayName("GlobalExceptionHandler 捕获 RedisConnectionFailureException 返回友好中文提示")
    void globalExceptionHandlerShouldReturnFriendlyChineseMessage()
    {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRequestURI()).thenReturn("/portal/booking");

        AjaxResult result = handler.handleRedisConnectionFailureException(
                new RedisConnectionFailureException("Connection refused"), request);

        assertEquals(HttpStatus.ERROR, result.get(AjaxResult.CODE_TAG));
        String msg = String.valueOf(result.get(AjaxResult.MSG_TAG));
        assertTrue(msg.contains("缓存服务暂不可用"), "应包含友好中文提示，实际为: " + msg);
    }
}
