package com.smartrent.ai.service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.smartrent.ai.domain.AiMessage;

/**
 * AI 对话服务（支持 SSE 流式输出 + 非流式超时控制 + 无 Key / 断网友好降级 + 按用户隔离落库）
 */
@Service
public class AiChatService
{
    private static final Logger log = LoggerFactory.getLogger(AiChatService.class);

    private static final String NO_KEY_FALLBACK_MSG =
            "【AI 助手离线降级提示】当前环境尚未配置有效的大模型 API Key（请通过环境变量 AI_API_KEY 或 DASHSCOPE_API_KEY 配置后重启服务）。"
          + "在未接入云端大模型期间，您仍可正常使用租客门户房源筛选、看房预约、合同账单及运维看板等全部平台核心功能。";

    @Autowired
    private ChatClient chatClient;

    @Autowired
    private AiMessageService messageService;

    @Value("${spring.ai.openai.chat.api-key:}")
    private String apiKey;

    @Value("${smartrent.ai.timeout-seconds:45}")
    private long timeoutSeconds;

    /**
     * 判断当前是否缺失有效大模型 API Key
     */
    public boolean isApiKeyUnavailable()
    {
        if (apiKey == null)
        {
            return true;
        }
        String trimmed = apiKey.trim();
        return trimmed.isEmpty()
                || trimmed.startsWith("sk-placeholder")
                || "demo".equalsIgnoreCase(trimmed)
                || "none".equalsIgnoreCase(trimmed);
    }

    public String chat(List<AiMessage> history, String conversationId, Long userId)
    {
        saveLastUserMessage(history, conversationId, userId);
        if (isApiKeyUnavailable())
        {
            log.warn("SmartRent AI 未配置有效 API Key，已触发友好降级回复（userId={}, conversationId={}）", userId, conversationId);
            messageService.save(conversationId, userId, "assistant", NO_KEY_FALLBACK_MSG, null);
            return NO_KEY_FALLBACK_MSG;
        }

        List<Message> messages = toSpringAiMessages(history);
        long effectiveTimeout = timeoutSeconds > 0 ? timeoutSeconds : 45L;
        CompletableFuture<String> future = CompletableFuture.supplyAsync(
                () -> chatClient.prompt().messages(messages).call().content()
        );
        try
        {
            String reply = future.get(effectiveTimeout, TimeUnit.SECONDS);
            if (reply == null || reply.isBlank())
            {
                reply = "【AI 助手提示】模型未返回有效内容，请换个问法重试。";
            }
            messageService.save(conversationId, userId, "assistant", reply, null);
            return reply;
        }
        catch (TimeoutException e)
        {
            future.cancel(true);
            log.warn("SmartRent AI 同步调用超时（{}s），已返回友好降级提示", effectiveTimeout);
            String fallback = buildTimeoutFallback(effectiveTimeout);
            messageService.save(conversationId, userId, "assistant", fallback, null);
            return fallback;
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            log.warn("SmartRent AI 同步调用被中断", e);
            String fallback = buildNetworkFallback();
            messageService.save(conversationId, userId, "assistant", fallback, null);
            return fallback;
        }
        catch (ExecutionException | RuntimeException e)
        {
            Throwable cause = (e instanceof ExecutionException && e.getCause() != null) ? e.getCause() : e;
            log.error("SmartRent AI 同步对话调用失败，已自动降级", cause);
            String fallback = buildNetworkFallback();
            messageService.save(conversationId, userId, "assistant", fallback, null);
            return fallback;
        }
    }

    public SseEmitter chatStream(List<AiMessage> history, String conversationId, Long userId)
    {
        saveLastUserMessage(history, conversationId, userId);
        long effectiveTimeout = timeoutSeconds > 0 ? timeoutSeconds : 45L;
        SseEmitter emitter = new SseEmitter(effectiveTimeout * 1000L + 15_000L);

        if (isApiKeyUnavailable())
        {
            log.warn("SmartRent AI 流式调用未配置有效 API Key，已返回友好降级提示（userId={}, conversationId={}）", userId, conversationId);
            CompletableFuture.runAsync(() -> {
                try
                {
                    emitter.send(NO_KEY_FALLBACK_MSG);
                    messageService.save(conversationId, userId, "assistant", NO_KEY_FALLBACK_MSG, null);
                    emitter.complete();
                }
                catch (Exception ignored)
                {
                    emitter.complete();
                }
            });
            return emitter;
        }

        List<Message> messages = toSpringAiMessages(history);
        StringBuilder fullReply = new StringBuilder();

        emitter.onTimeout(() -> {
            log.warn("SmartRent AI SSE 连接超时（{}s）", effectiveTimeout);
            try
            {
                String fallback = buildTimeoutFallback(effectiveTimeout);
                emitter.send("\n" + fallback);
                emitter.complete();
            }
            catch (Exception ignored)
            {
                emitter.complete();
            }
        });

        CompletableFuture.runAsync(() -> {
            try
            {
                chatClient.prompt().messages(messages)
                        .stream()
                        .content()
                        .timeout(Duration.ofSeconds(effectiveTimeout))
                        .subscribe(
                                chunk -> {
                                    fullReply.append(chunk);
                                    try { emitter.send(chunk); } catch (Exception ignored) {}
                                },
                                err -> {
                                    log.error("SmartRent AI 流式对话异常，已自动降级", err);
                                    String fallback = (err instanceof TimeoutException
                                            || (err.getCause() instanceof TimeoutException))
                                            ? buildTimeoutFallback(effectiveTimeout)
                                            : buildNetworkFallback();
                                    try
                                    {
                                        String out = fullReply.isEmpty() ? fallback : ("\n" + fallback);
                                        emitter.send(out);
                                        messageService.save(conversationId, userId, "assistant",
                                                fullReply.isEmpty() ? fallback : fullReply.toString() + "\n" + fallback, null);
                                        emitter.complete();
                                    }
                                    catch (Exception ignored)
                                    {
                                        emitter.complete();
                                    }
                                },
                                () -> {
                                    messageService.save(conversationId, userId, "assistant", fullReply.toString(), null);
                                    try { emitter.complete(); } catch (Exception ignored) {}
                                }
                        );
            }
            catch (Exception e)
            {
                log.error("SmartRent AI 流式调用启动异常，已自动降级", e);
                String fallback = buildNetworkFallback();
                try
                {
                    emitter.send(fallback);
                    messageService.save(conversationId, userId, "assistant", fallback, null);
                    emitter.complete();
                }
                catch (Exception ignored)
                {
                    emitter.complete();
                }
            }
        });
        return emitter;
    }

    private String buildTimeoutFallback(long seconds)
    {
        return "【AI 助手超时降级提示】大模型响应超过 " + seconds + " 秒，当前网络或模型服务负载较高，请稍后重试；"
                + "平台房源查询、看房预约、合同账单与设备运维功能不受影响。";
    }

    private String buildNetworkFallback()
    {
        return "【AI 助手离线降级提示】当前无法连接大模型服务（可能处于断网环境、API Key 无效或上游服务暂时不可用），"
                + "系统已自动降级为提示模式，不影响房源、预约、账单及运维看板等核心功能正常使用。";
    }

    private void saveLastUserMessage(List<AiMessage> history, String conversationId, Long userId)
    {
        if (history == null || history.isEmpty()) return;
        for (int i = history.size() - 1; i >= 0; i--)
        {
            AiMessage m = history.get(i);
            if ("user".equalsIgnoreCase(m.getRole()))
            {
                messageService.save(conversationId, userId, "user", m.getContent(), null);
                return;
            }
        }
    }

    private List<Message> toSpringAiMessages(List<AiMessage> history)
    {
        List<Message> res = new ArrayList<>();
        if (history == null) return res;
        for (AiMessage m : history)
        {
            if (m.getContent() == null || m.getContent().isBlank()) continue;
            if ("assistant".equalsIgnoreCase(m.getRole())) res.add(new AssistantMessage(m.getContent()));
            else if ("system".equalsIgnoreCase(m.getRole())) res.add(new SystemMessage(m.getContent()));
            else res.add(new UserMessage(m.getContent()));
        }
        return res;
    }
}
