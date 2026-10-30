package com.free.ai.model.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDateTime;

@Data
@Document(collection = "ai_conversations")
public class AiConversationDoc {

    @Id
    private String id;

    private String userId;
    private String title;
    private String scene;
    private String pageId;
    private String lastMessagePreview;

    private Integer messageCount = 0;
    private Long promptTokens = 0L;
    private Long completionTokens = 0L;
    private Long totalTokens = 0L;

    /** 0 正常 / 1 已删（消息保留，只能通过所属会话访问） */
    private Integer deleted = 0;
    private LocalDateTime deletedAt;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private LocalDateTime lastMessageAt;
}
