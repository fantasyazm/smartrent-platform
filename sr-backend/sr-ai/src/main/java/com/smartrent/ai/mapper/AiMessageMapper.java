package com.smartrent.ai.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Param;
import com.smartrent.ai.domain.AiMessage;

/** AI 对话历史 Mapper（严格按 user_id + conversation_id 隔离） */
public interface AiMessageMapper
{
    List<AiMessage> selectByConversationAndUser(@Param("conversationId") String conversationId,
                                                @Param("userId") Long userId);

    int insertMessage(AiMessage msg);

    int deleteByConversationAndUser(@Param("conversationId") String conversationId,
                                    @Param("userId") Long userId);
}
