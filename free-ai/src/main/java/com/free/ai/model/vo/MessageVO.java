package com.free.ai.model.vo;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Builder
public class MessageVO {

    private String id;
    private String role;
    private String scene;
    private String content;
    private String explanation;
    private String status;
    private String model;
    private String upstreamModel;
    private String promptVersion;
    private String finishReason;
    private int promptTokens;
    private int completionTokens;
    private int totalTokens;
    private boolean usageEstimated;
    private String schemaHash;
    private int resultSchemaBytes;
    private String resultType;
    private boolean truncated;
    private int reasoningChars;
    private Integer errorCode;
    private String errorMessage;
    private LocalDateTime createdAt;
    private LocalDateTime completedAt;
}
