package com.smartrent.ai.controller;

import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.smartrent.ai.domain.AiChatRequest;
import com.smartrent.ai.domain.AiMessage;
import com.smartrent.ai.service.AiChatService;
import com.smartrent.ai.service.AiMessageService;
import com.smartrent.common.core.controller.BaseController;
import com.smartrent.common.core.domain.AjaxResult;
import com.smartrent.common.utils.SecurityUtils;

/**
 * SmartRent AI 智能助手接口（按当前登录用户 user_id 隔离会话历史）
 */
@RestController
@RequestMapping("/ai")
public class AiChatController extends BaseController
{
    @Autowired
    private AiChatService chatService;

    @Autowired
    private AiMessageService messageService;

    @PreAuthorize("@ss.hasPermi('sr:ai:use')")
    @PostMapping("/chat")
    public AjaxResult chat(@RequestBody AiChatRequest req)
    {
        Long uid = SecurityUtils.getUserId();
        String reply = chatService.chat(req.getMessages(), req.getConversationId(), uid);
        return AjaxResult.success("ok", reply);
    }

    @PreAuthorize("@ss.hasPermi('sr:ai:use')")
    @PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chatStream(@RequestBody AiChatRequest req)
    {
        Long uid = SecurityUtils.getUserId();
        return chatService.chatStream(req.getMessages(), req.getConversationId(), uid);
    }

    @PreAuthorize("@ss.hasPermi('sr:ai:use')")
    @GetMapping("/history")
    public AjaxResult history(@RequestParam String conversationId)
    {
        List<AiMessage> list = messageService.loadHistory(conversationId, SecurityUtils.getUserId());
        return AjaxResult.success(list);
    }

    @PreAuthorize("@ss.hasPermi('sr:ai:use')")
    @DeleteMapping("/history")
    public AjaxResult clear(@RequestParam String conversationId)
    {
        messageService.clearHistory(conversationId, SecurityUtils.getUserId());
        return AjaxResult.success("会话已清空");
    }
}
