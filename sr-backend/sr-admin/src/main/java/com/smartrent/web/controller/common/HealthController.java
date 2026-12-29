package com.smartrent.web.controller.common;

import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.connection.RedisConnectionCommands;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 轻量依赖健康检查端点（供容器探针与监控调用）：
 * 仅执行 PostgreSQL SELECT 1 与 Redis PING，不触发全库 SCAN，依赖异常时返回 HTTP 503 且不泄露内部异常详情。
 */
@RestController
public class HealthController
{
    private static final Logger log = LoggerFactory.getLogger(HealthController.class);

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    @GetMapping("/health")
    public ResponseEntity<Map<String, Object>> health()
    {
        boolean pgUp = checkPostgres();
        boolean redisUp = checkRedis();
        boolean allUp = pgUp && redisUp;

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", allUp ? "UP" : "DOWN");
        body.put("postgres", pgUp ? "UP" : "DOWN");
        body.put("redis", redisUp ? "UP" : "DOWN");

        return ResponseEntity
                .status(allUp ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE)
                .body(body);
    }

    private boolean checkPostgres()
    {
        try
        {
            Integer res = jdbcTemplate.queryForObject("SELECT 1", Integer.class);
            return Integer.valueOf(1).equals(res);
        }
        catch (Exception e)
        {
            log.warn("健康检查 PostgreSQL 探测失败: {}", e.getMessage());
            return false;
        }
    }

    private boolean checkRedis()
    {
        try
        {
            String pong = stringRedisTemplate.execute((RedisCallback<String>) RedisConnectionCommands::ping);
            return pong != null && "PONG".equalsIgnoreCase(pong.trim());
        }
        catch (Exception e)
        {
            log.warn("健康检查 Redis 探测失败: {}", e.getMessage());
            return false;
        }
    }
}
