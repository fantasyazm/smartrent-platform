package com.smartrent.rental;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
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
import com.smartrent.common.constant.Constants;
import com.smartrent.common.core.domain.AjaxResult;
import com.smartrent.common.core.domain.model.LoginUser;
import com.smartrent.common.core.redis.RedisCache;
import com.smartrent.framework.security.filter.JwtAuthenticationTokenFilter;
import com.smartrent.framework.security.handle.AuthenticationEntryPointImpl;
import com.smartrent.framework.web.service.TokenService;

/**
 * 纯单元测试（不启动 Spring Boot 全量容器、不连接 PG/Redis、不占 8088 端口）：
 * 验证畸形/篡改/外站签名/缺 uuid/已过期 Authorization 请求头按匿名放行，
 * 公开接口正常返回 200，受保护 /getInfo 触发认证入口返回业务 401。
 */
@DisplayName("Token 解析容错与公开/受保护接口 401 行为单元测试")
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
}
