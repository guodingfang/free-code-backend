package com.free.ai.model.vo;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Builder
public class ConversationVO {

    private String id;
    private String title;
    private String scene;
    private String pageId;
    private String lastMessagePreview;
    private int messageCount;
    private long promptTokens;
    private long completionTokens;
    private long totalTokens;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private LocalDateTime lastMessageAt;
}
