package com.smartrent.ai.service;

import java.util.Collections;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import com.smartrent.ai.domain.AiMessage;
import com.smartrent.ai.mapper.AiMessageMapper;

/** AI 会话历史落库服务（严格按 userId + conversationId 隔离多用户会话） */
@Service
public class AiMessageService
{
    @Autowired
    private AiMessageMapper mapper;

    public List<AiMessage> loadHistory(String conversationId, Long userId)
    {
        if (conversationId == null || conversationId.isBlank() || userId == null)
        {
            return Collections.emptyList();
        }
        return mapper.selectByConversationAndUser(conversationId, userId);
    }

    public void save(String conversationId, Long userId, String role, String content, String toolCalls)
    {
        if (conversationId == null || conversationId.isBlank()
                || userId == null
                || content == null || content.isBlank())
        {
            return;
        }
        AiMessage msg = new AiMessage();
        msg.setConversationId(conversationId);
        msg.setUserId(userId);
        msg.setRole(role);
        msg.setContent(content);
        msg.setToolCalls(toolCalls);
        mapper.insertMessage(msg);
    }

    public void clearHistory(String conversationId, Long userId)
    {
        if (conversationId == null || conversationId.isBlank() || userId == null)
        {
            return;
        }
        mapper.deleteByConversationAndUser(conversationId, userId);
    }
}
