package com.smartrent.rental;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.smartrent.RuoYiApplication;
import com.smartrent.ai.domain.AiMessage;
import com.smartrent.ai.service.AiChatService;
import com.smartrent.ai.service.AiMessageService;
import com.smartrent.ai.service.SrAiTools;
import com.smartrent.common.core.domain.entity.SysUser;
import com.smartrent.common.core.domain.model.LoginUser;
import com.smartrent.framework.web.service.SysPermissionService;
import com.smartrent.framework.web.service.TokenService;
import com.smartrent.rental.domain.SrBooking;
import com.smartrent.rental.mapper.SrOpsMapper;

/**
 * 场景 5：RBAC 越权拦截（管理端权限矩阵 + 租客防越权取消他人预约/支付他人账单）
 *       + AI 多用户会话按 user_id 隔离 + AI 无 Key 友好中文降级 + 知识库相对路径检索验证
 */
@SpringBootTest(classes = RuoYiApplication.class)
@DisplayName("RBAC 防越权与 AI 多用户会话隔离/降级集成测试")
class SrRbacAndAiIsolationIntegrationTest
{
    @Autowired
    private WebApplicationContext webApplicationContext;

    @Autowired
    @Qualifier("springSecurityFilterChain")
    private Filter springSecurityFilterChain;

    @Autowired
    private com.smartrent.system.service.ISysUserService userService;

    @Autowired
    private SysPermissionService permissionService;

    @Autowired
    private TokenService tokenService;

    @Autowired
    private SrOpsMapper opsMapper;

    @Autowired
    private AiMessageService aiMessageService;

    @Autowired
    private AiChatService aiChatService;

    @Autowired
    private SrAiTools srAiTools;

    private MockMvc mockMvc;

    private final List<String> issuedTokenUuids = new ArrayList<>();
    private final List<String> createdConversationIds = new ArrayList<>();

    @BeforeEach
    void setUp()
    {
        this.mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
                .addFilters(springSecurityFilterChain)
                .build();
    }

    @AfterEach
    void tearDown()
    {
        // 清理测试签发的 Redis 登录 Token
        for (String uuid : issuedTokenUuids)
        {
            tokenService.delLoginUser(uuid);
        }
        issuedTokenUuids.clear();

        // 清理测试写入的 AI 会话消息（按所有测试用户逐一清理）
        for (String convId : createdConversationIds)
        {
            aiMessageService.clearHistory(convId, 1L);
            aiMessageService.clearHistory(convId, 100L);
            aiMessageService.clearHistory(convId, 102L);
            aiMessageService.clearHistory(convId, 103L);
        }
        createdConversationIds.clear();
        RequestContextHolder.resetRequestAttributes();
    }

    private String issueBearerToken(String username)
    {
        SysUser user = userService.selectUserByUserName(username);
        assertNotNull(user, "测试账号应存在：" + username);
        LoginUser loginUser = new LoginUser(user.getUserId(), user.getDeptId(), user,
                permissionService.getMenuPermission(user));
        MockHttpServletRequest mockReq = new MockHttpServletRequest();
        mockReq.addHeader("User-Agent", "JUnit-MockMvc");
        mockReq.setRemoteAddr("127.0.0.1");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(mockReq));
        String jwt = tokenService.createToken(loginUser);
        issuedTokenUuids.add(loginUser.getToken());
        return "Bearer " + jwt;
    }

    @Test
    @DisplayName("普通租客调用管理端接口被拒绝返回 403，房东/管理员按角色权限放行")
    void shouldEnforceRbacAcrossTenantLandlordAndAdmin() throws Exception
    {
        String tenantToken = issueBearerToken("tenant1");
        String landlordToken = issueBearerToken("landlord1");
        String adminToken = issueBearerToken("admin");

        // 1. 门户公开接口无需 Token 放行
        mockMvc.perform(get("/portal/public/houses/hot"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        // 2. 普通租客调用管理端接口必须被拦截返回 403
        mockMvc.perform(get("/rental/house/list").header("Authorization", tenantToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(403));

        mockMvc.perform(get("/rental/dashboard/stats").header("Authorization", tenantToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(403));

        mockMvc.perform(get("/rental/alertRule/list").header("Authorization", tenantToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(403));

        // 3. 房东可访问已授权运营接口（房源列表、小区下拉、看板统计）
        mockMvc.perform(get("/rental/house/list").header("Authorization", landlordToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        mockMvc.perform(get("/rental/community/list").header("Authorization", landlordToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        mockMvc.perform(get("/rental/dashboard/stats").header("Authorization", landlordToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        // 4. 房东调用未授权的管理员专属接口（告警规则、新增小区）被拒返回 403
        mockMvc.perform(get("/rental/alertRule/list").header("Authorization", landlordToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(403));

        mockMvc.perform(post("/rental/community")
                        .header("Authorization", landlordToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"越权小区\",\"district\":\"滨河区\",\"address\":\"测试地址\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(403));

        // 5. 管理员拥有全权，告警规则与小区列表均可正常访问
        mockMvc.perform(get("/rental/alertRule/list").header("Authorization", adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    @DisplayName("租客越权取消他人预约或代付他人账单被拦截返回 403，且原数据不被篡改")
    void shouldRejectCrossTenantBookingCancelAndBillPay() throws Exception
    {
        String tenant2Token = issueBearerToken("tenant2");

        // 演示数据 booking_id=1 属于 tenant1(102)，状态为 '0'（待审批）
        SrBooking beforeBooking = opsMapper.selectBookingById(1L);
        assertNotNull(beforeBooking);
        assertEquals(102L, beforeBooking.getTenantId(), "演示预约 1 应归属 tenant1(102)");

        // tenant2(103) 越权取消 tenant1 的预约 -> 必须拦截返回 403
        mockMvc.perform(put("/portal/user/bookings/1/cancel").header("Authorization", tenant2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(403));

        SrBooking afterBooking = opsMapper.selectBookingById(1L);
        assertEquals(beforeBooking.getStatus(), afterBooking.getStatus(), "越权取消失败后原预约状态不得变更");

        // 演示数据 bill_id=2 属于 tenant1(102) 待支付租金账单，tenant2 尝试越权支付 -> 返回 403
        mockMvc.perform(put("/portal/user/bills/2/pay")
                        .header("Authorization", tenant2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"payMethod\":\"微信支付\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(403));
    }

    @Test
    @DisplayName("AI 历史消息查询、保存与清空严格按 (user_id, conversation_id) 隔离")
    void shouldIsolateAiHistoryByUserIdAndConversationId() throws Exception
    {
        String sharedConvId = "ut-iso-" + UUID.randomUUID().toString().substring(0, 8);
        createdConversationIds.add(sharedConvId);

        String tenant1Token = issueBearerToken("tenant1");
        String tenant2Token = issueBearerToken("tenant2");

        // 同一个 conversationId 下分别写入 tenant1(102) 与 tenant2(103) 的对话消息
        aiMessageService.save(sharedConvId, 102L, "user", "租客1隐私提问：预算2500一居室", null);
        aiMessageService.save(sharedConvId, 103L, "user", "租客2隐私提问：LOFT续租政策", null);

        // 1. tenant1 查询只能看到自己的消息，看不到 tenant2 的内容
        String t1Resp = mockMvc.perform(get("/ai/history")
                        .param("conversationId", sharedConvId)
                        .header("Authorization", tenant1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn().getResponse().getContentAsString();
        JSONArray t1Data = JSON.parseObject(t1Resp).getJSONArray("data");
        assertEquals(1, t1Data.size(), "tenant1 只能看到自己的 1 条会话记录");
        assertTrue(t1Data.getJSONObject(0).getString("content").contains("租客1隐私提问"));

        // 2. tenant2 查询只能看到自己的消息
        String t2Resp = mockMvc.perform(get("/ai/history")
                        .param("conversationId", sharedConvId)
                        .header("Authorization", tenant2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn().getResponse().getContentAsString();
        JSONArray t2Data = JSON.parseObject(t2Resp).getJSONArray("data");
        assertEquals(1, t2Data.size(), "tenant2 只能看到自己的 1 条会话记录");
        assertTrue(t2Data.getJSONObject(0).getString("content").contains("租客2隐私提问"));

        // 3. tenant2 清空该 conversationId，不能误删 tenant1 的记录
        mockMvc.perform(delete("/ai/history")
                        .param("conversationId", sharedConvId)
                        .header("Authorization", tenant2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        List<AiMessage> t2AfterClear = aiMessageService.loadHistory(sharedConvId, 103L);
        List<AiMessage> t1AfterClear = aiMessageService.loadHistory(sharedConvId, 102L);
        assertTrue(t2AfterClear.isEmpty(), "tenant2 清空后自身历史应为空");
        assertEquals(1, t1AfterClear.size(), "tenant2 清空操作不得影响 tenant1 的历史消息");
    }

    @Test
    @DisplayName("AI 无有效 API Key 时返回友好中文降级回复（非 500），且知识库可跨目录检索")
    void shouldFallbackGracefullyWithoutApiKeyAndLoadKnowledgeDocs() throws Exception
    {
        // 验证知识库相对路径/classpath 兜底可正常检索到押金退还政策
        String policyResult = srAiTools.searchRentalPolicyDocs("押金");
        assertNotNull(policyResult);
        assertFalse(policyResult.contains("未找到知识库文档"), "知识库应通过相对路径或 classpath 正常加载");
        assertTrue(policyResult.contains("押金"), "知识库检索结果应包含押金相关政策内容");

        // 若测试环境为默认占位 Key，直接通过 MockMvc 验证 /ai/chat 返回友好中文降级提示（HTTP 200, code 200）
        if (aiChatService.isApiKeyUnavailable())
        {
            String convId = "ut-fallback-" + UUID.randomUUID().toString().substring(0, 8);
            createdConversationIds.add(convId);
            String tenant1Token = issueBearerToken("tenant1");

            String body = "{\"conversationId\":\"" + convId + "\",\"messages\":[{\"role\":\"user\",\"content\":\"你好，帮我查下空置房源\"}]}";
            String resp = mockMvc.perform(post("/ai/chat")
                            .header("Authorization", tenant1Token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(200))
                    .andReturn().getResponse().getContentAsString();

            JSONObject json = JSON.parseObject(resp);
            String reply = json.getString("data");
            assertNotNull(reply);
            assertTrue(reply.contains("降级提示"), "无有效 Key 时应返回友好中文降级提示而非 500");
        }
    }

    @Test
    @DisplayName("OpenAPI Swagger 分组正确扫描 rental 与 ai 业务控制器")
    void shouldExposeSwaggerOpenApiGroupsForRentalAndAi() throws Exception
    {
        String rentalDocs = mockMvc.perform(get("/v3/api-docs/rental"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(rentalDocs.contains("/rental/house/list"), "rental 分组应包含房源管理接口");
        assertTrue(rentalDocs.contains("/portal/public/houses/hot"), "rental 分组应包含门户公开接口");

        String aiDocs = mockMvc.perform(get("/v3/api-docs/ai"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(aiDocs.contains("/ai/chat"), "ai 分组应包含 AI 对话接口");
        assertTrue(aiDocs.contains("/ai/history"), "ai 分组应包含 AI 历史接口");
    }

    @Test
    @DisplayName("携带失效/签名不匹配/畸形 Authorization 头访问 permitAll 公开接口不返回 401，受保护接口正常返回 401")
    void shouldAllowPublicEndpointsWithInvalidOrStaleAuthorizationHeader() throws Exception
    {
        // 1. 畸形 JWT
        String malformedHeader = "Bearer not-a-valid-jwt";

        // 2. 其他项目不同密钥签发的 HS512 JWT（模拟同主机 Cookie 串号）
        byte[] foreignKeyBytes = MessageDigest.getInstance("SHA-512")
                .digest("other_project_signing_secret_for_isolation_test".getBytes(StandardCharsets.UTF_8));
        String foreignJwt = Jwts.builder()
                .claims(Map.of("login_user_key", UUID.randomUUID().toString()))
                .signWith(Keys.hmacShaKeyFor(foreignKeyBytes), Jwts.SIG.HS512)
                .compact();
        String foreignHeader = "Bearer " + foreignJwt;

        // 3. 本项目签发但 Redis DB 1 中已被清除/过期的旧 JWT
        String expiredHeader = issueBearerToken("tenant1");
        String issuedUuid = issuedTokenUuids.remove(issuedTokenUuids.size() - 1);
        tokenService.delLoginUser(issuedUuid);

        for (String invalidAuth : List.of(malformedHeader, foreignHeader, expiredHeader))
        {
            // permitAll 公开接口必须正常放行返回 200
            mockMvc.perform(get("/portal/public/houses/hot").header("Authorization", invalidAuth))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(200));

            mockMvc.perform(get("/portal/public/summary").header("Authorization", invalidAuth))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(200));

            mockMvc.perform(get("/captchaImage").header("Authorization", invalidAuth))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(200));

            // 受保护接口 /getInfo 仍严格返回业务 401（而非 500）
            mockMvc.perform(get("/getInfo").header("Authorization", invalidAuth))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(401));
        }
    }
}
