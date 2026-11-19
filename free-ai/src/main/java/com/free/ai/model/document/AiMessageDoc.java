package com.free.ai.model.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDateTime;
import java.util.List;

@Data
@Document(collection = "ai_messages")
public class AiMessageDoc {

    @Id
    private String id;

    private String conversationId;
    private String userId;
    /** user / assistant */
    private String role;
    private String scene;

    /** user：用户原文；assistant：模型输出（页面场景为 JSON 文本） */
    private String content;
    /** assistant 对本次修改的自然语言说明 */
    private String explanation;

    /**
     * 本轮 user 消息引用的参考图 id（只存 id，不存 base64）。
     * <p>
     * 用途仅限前端展示「这轮用过哪张图」；历史回放**不带**图 ——
     * 一轮 4 张图约 2k prompt tokens，历史窗口全回放会让请求膨胀十几倍，而首轮已经看过图。
     */
    private List<String> imageIds;

    /** streaming / final / failed / cancelled */
    private String status;

    private String model;
    private String upstreamModel;
    private String promptVersion;
    private String finishReason;

    private Integer promptTokens;
    private Integer completionTokens;
    private Integer totalTokens;
    private Boolean usageEstimated;

    /** 输出 schema 的 sha256 前 16 位，便于前端判断是否变化 */
    private String schemaHash;
    private Integer resultSchemaBytes;
    /** full / raw */
    private String resultType;
    private Boolean truncated;
    private Integer reasoningChars;

    private Integer errorCode;
    private String errorMessage;

    private LocalDateTime createdAt;
    private LocalDateTime completedAt;
}
