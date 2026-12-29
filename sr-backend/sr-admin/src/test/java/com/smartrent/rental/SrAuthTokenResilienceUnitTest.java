package com.smartrent.rental;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.smartrent.common.constant.CacheConstants;
import com.smartrent.common.constant.Constants;
import com.smartrent.common.core.domain.AjaxResult;
import com.smartrent.common.core.domain.model.LoginUser;
import com.smartrent.common.core.redis.RedisCache;
import com.smartrent.framework.security.filter.JwtAuthenticationTokenFilter;
import com.smartrent.framework.security.handle.AuthenticationEntryPointImpl;
import com.smartrent.framework.web.service.TokenService;

/**
 * 纯单元测试（不启动 Spring Boot 全量容器、不连接 PG/Redis、不占 8088 端口）：
 * 1. 验证畸形/篡改/外站签名/缺 uuid/已过期 Authorization 请求头按匿名放行，受保护接口返回 401；
 * 2. 验证 Redis 故障时受保护接口返回 HTTP 503 而非 401，防止清退在线用户；
 * 3. 验证 verifyToken 仅原子 EXPIRE 续期，绝不通过 setCacheObject 复活已注销会话或覆盖新权限。
 */
@DisplayName("Token 解析容错、Redis 503 保护与防会话复活单元测试")
class SrAuthTokenResilienceUnitTest
{
    private static final String TEST_SECRET = "smartrent-unit-test-secret-key-at-least-32-bytes";

    private TokenService tokenService;
    private RedisCache redisCache;
    private JwtAuthenticationTokenFilter jwtFilter;
    private AuthenticationEntryPointImpl entryPoint;
    private MockMvc mockMvc;

    @RestController
    static class StubPortalController
    {
        @GetMapping("/portal/public/summary")
        public AjaxResult summary()
        {
            return AjaxResult.success(Map.of("ok", true));
        }

        @GetMapping("/portal/public/houses/hot")
        public AjaxResult hotHouses()
        {
            return AjaxResult.success(List.of());
        }
    }

    @BeforeEach
    void setUp()
    {
        SecurityContextHolder.clearContext();
        redisCache = mock(RedisCache.class);
        tokenService = new TokenService();
        ReflectionTestUtils.setField(tokenService, "header", "Authorization");
        ReflectionTestUtils.setField(tokenService, "secret", TEST_SECRET);
        ReflectionTestUtils.setField(tokenService, "expireTime", 30);
        ReflectionTestUtils.setField(tokenService, "redisCache", redisCache);

        jwtFilter = new JwtAuthenticationTokenFilter();
        ReflectionTestUtils.setField(jwtFilter, "tokenService", tokenService);

        entryPoint = new AuthenticationEntryPointImpl();
        mockMvc = MockMvcBuilders.standaloneSetup(new StubPortalController())
                .addFilters(jwtFilter)
                .build();
    }

    @AfterEach
    void tearDown()
    {
        SecurityContextHolder.clearContext();
    }

    private String signToken(String secret, Map<String, Object> claims) throws Exception
    {
        byte[] keyBytes = MessageDigest.getInstance("SHA-512")
                .digest(secret.getBytes(StandardCharsets.UTF_8));
        return Jwts.builder()
                .claims(claims)
                .subject(String.valueOf(claims.getOrDefault(Constants.JWT_USERNAME, "")))
                .issuedAt(new Date())
                .signWith(Keys.hmacShaKeyFor(keyBytes), Jwts.SIG.HS512)
                .compact();
    }

    @Test
    @DisplayName("缺失 uuid 的合法签名令牌直接返回 null，不访问 Redis")
    void shouldReturnNullWithoutRedisLookupWhenUuidMissing() throws Exception
    {
        String jwtWithoutUuid = signToken(TEST_SECRET, Map.of("sub", "anonymous-probe"));
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/portal/public/summary");
        req.addHeader("Authorization", "Bearer " + jwtWithoutUuid);

        LoginUser user = tokenService.getLoginUser(req);
        assertNull(user);
        verify(redisCache, never()).getCacheObject(anyString());
    }

    @Test
    @DisplayName("畸形/篡改/外站签名/过期 Authorization 头访问公开接口返回 200，访问 /getInfo 返回业务 401")
    void shouldAllowPublicEndpointsAndReturn401OnGetInfoForInvalidTokens() throws Exception
    {
        String malformedHeader = "Bearer not-a-valid-jwt";
        String foreignHeader = "Bearer " + signToken(
                "other_project_signing_secret_for_isolation_test",
                Map.of(Constants.LOGIN_USER_KEY, UUID.randomUUID().toString()));
        String missingUuidHeader = "Bearer " + signToken(TEST_SECRET, Map.of("foo", "bar"));
        String expiredUuid = UUID.randomUUID().toString();
        String expiredHeader = "Bearer " + signToken(TEST_SECRET, Map.of(Constants.LOGIN_USER_KEY, expiredUuid));
        when(redisCache.getCacheObject(anyString())).thenReturn(null);

        for (String invalidAuth : List.of(malformedHeader, foreignHeader, missingUuidHeader, expiredHeader))
        {
            SecurityContextHolder.clearContext();
            mockMvc.perform(get("/portal/public/summary").header("Authorization", invalidAuth))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(200));

            SecurityContextHolder.clearContext();
            mockMvc.perform(get("/portal/public/houses/hot").header("Authorization", invalidAuth))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(200));

            // 验证过滤器未注入任何认证态，随后受保护接口 /getInfo 进入认证失败入口返回业务 401
            SecurityContextHolder.clearContext();
            MockHttpServletRequest protectedReq = new MockHttpServletRequest("GET", "/getInfo");
            protectedReq.addHeader("Authorization", invalidAuth);
            MockHttpServletResponse protectedResp = new MockHttpServletResponse();

            jwtFilter.doFilter(protectedReq, protectedResp, (req, res) -> {
                assertNull(SecurityContextHolder.getContext().getAuthentication(),
                        "失效令牌不得注入 SecurityContext 认证态");
                entryPoint.commence(protectedReq, protectedResp,
                        new InsufficientAuthenticationException("Full authentication is required"));
            });

            assertEquals(200, protectedResp.getStatus());
            JSONObject body = JSON.parseObject(protectedResp.getContentAsString(StandardCharsets.UTF_8));
            assertEquals(401, body.getIntValue("code"), "受保护接口 /getInfo 应返回业务状态码 401");
        }
    }

    @Test
    @DisplayName("Redis 故障时受保护接口返回 HTTP 503 而非 401，公开只读接口仍按匿名放行返回 200")
    void shouldReturn503OnProtectedEndpointsAnd200OnPublicWhenRedisFails() throws Exception
    {
        String validUuid = UUID.randomUUID().toString();
        String validAuth = "Bearer " + signToken(TEST_SECRET, Map.of(
                Constants.LOGIN_USER_KEY, validUuid,
                Constants.JWT_USERNAME, "tenant1"));
        when(redisCache.getCacheObject(CacheConstants.LOGIN_TOKEN_KEY + validUuid))
                .thenThrow(new RedisConnectionFailureException("Connection refused"));

        // 1. 受保护接口返回 HTTP 503，绝不误发 401 踢出在线用户
        MockHttpServletRequest protectedReq = new MockHttpServletRequest("GET", "/getInfo");
        protectedReq.addHeader("Authorization", validAuth);
        MockHttpServletResponse protectedResp = new MockHttpServletResponse();

        jwtFilter.doFilter(protectedReq, protectedResp, (req, res) -> {
            fail("Redis 故障时受保护接口不应放行到下游或触发 401 入口");
        });

        assertEquals(503, protectedResp.getStatus());
        JSONObject body = JSON.parseObject(protectedResp.getContentAsString(StandardCharsets.UTF_8));
        assertEquals(503, body.getIntValue("code"));
        assertTrue(body.getString("msg").contains("认证缓存服务暂不可用"));

        // 2. 公开只读接口即便携带旧 Token，在 Redis 故障时仍按匿名放行返回 200
        SecurityContextHolder.clearContext();
        mockMvc.perform(get("/portal/public/summary").header("Authorization", validAuth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    @DisplayName("verifyToken 仅执行原子 EXPIRE 续期，绝不调用 setCacheObject 复活已注销会话")
    void verifyTokenMustNotReviveLoggedOutSession()
    {
        String uuid = UUID.randomUUID().toString();
        LoginUser loginUser = new LoginUser();
        loginUser.setToken(uuid);
        // 剩余有效期不足 20 分钟，触发续期分支
        loginUser.setExpireTime(System.currentTimeMillis() + 5 * 60 * 1000L);

        // 模拟并发 /logout 已删除 Redis 会话键 -> expire 返回 false
        when(redisCache.expire(CacheConstants.LOGIN_TOKEN_KEY + uuid, 30, TimeUnit.MINUTES)).thenReturn(false);

        tokenService.verifyToken(loginUser);

        verify(redisCache, times(1)).expire(CacheConstants.LOGIN_TOKEN_KEY + uuid, 30, TimeUnit.MINUTES);
        verify(redisCache, never()).setCacheObject(anyString(), any(), anyInt(), any());
        verify(redisCache, never()).setCacheObject(anyString(), any());
    }

    @Test
    @DisplayName("getUsernameFromToken 能正确读取 JWT subject，且 setLoginUser 仅更新已存在会话")
    void shouldExtractUsernameAndUpdateExistingSessionOnly() throws Exception
    {
        String token = signToken(TEST_SECRET, Map.of(
                Constants.LOGIN_USER_KEY, UUID.randomUUID().toString(),
                Constants.JWT_USERNAME, "landlord1"));
        assertEquals("landlord1", tokenService.getUsernameFromToken(token));

        LoginUser user = new LoginUser();
        user.setToken("session-token-1");
        when(redisCache.setCacheObjectIfPresent(anyString(), eq(user), eq(30), eq(TimeUnit.MINUTES))).thenReturn(false);

        tokenService.setLoginUser(user);
        verify(redisCache, times(1)).setCacheObjectIfPresent(
                CacheConstants.LOGIN_TOKEN_KEY + "session-token-1", user, 30, TimeUnit.MINUTES);
        verify(redisCache, never()).setCacheObject(anyString(), any(), anyInt(), any());
    }
}
