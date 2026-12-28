package com.smartrent.ai.config;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import com.smartrent.ai.service.SrAiTools;

/**
 * Spring AI ChatClient 配置（统一挂载 SmartRent 业务查询工具与本地知识库工具）
 */
@Configuration
public class AiConfig
{
    private static final String SYSTEM_PROMPT =
            "你是「SmartRent 智慧租房与房源运维平台」的 AI 智能助手，同时服务于租客找房咨询与房东/管理员日常运维。"
          + "你可以调用平台工具查询真实数据库中的房源、看房预约、报修保洁工单、租约合同、租金账单、智能水电门锁异常告警与运营统计，"
          + "也可以调用政策知识库工具查阅签约、押金退还、看房流程、报修 SLA 与告警阈值规范。"
          + "回答务必基于工具返回的真实数据，使用简洁清晰的简体中文（可适当使用列表和重点加粗）；没有查到的信息如实说明，不得编造数据。";

    @Bean
    public ChatClient chatClient(ChatClient.Builder builder, SrAiTools srAiTools)
    {
        return builder
                .defaultSystem(SYSTEM_PROMPT)
                .defaultTools(srAiTools)
                .build();
    }
}
