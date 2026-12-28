package com.smartrent.ai.domain;

import java.util.List;

/** AI 对话请求体 */
public class AiChatRequest
{
    private String conversationId;
    private String scene; // portal / admin
    private List<AiMessage> messages;

    public String getConversationId() { return conversationId; }
    public void setConversationId(String conversationId) { this.conversationId = conversationId; }
    public String getScene() { return scene; }
    public void setScene(String scene) { this.scene = scene; }
    public List<AiMessage> getMessages() { return messages; }
    public void setMessages(List<AiMessage> messages) { this.messages = messages; }
}
