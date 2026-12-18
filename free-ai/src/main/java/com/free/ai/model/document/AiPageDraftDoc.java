package com.free.ai.model.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDateTime;

/**
 * Plan 草稿（先规划后生成）。
 * <p>
 * 只存规划结果与归属，不存用户原始 PageSchema；TTL 索引按 {@code expiresAt} 清理。
 */
@Data
@Document(collection = "ai_page_drafts")
public class AiPageDraftDoc {

    @Id
    private String id;

    private String userId;
    private String conversationId;
    private String pageId;

    /**
     * 规划时使用的模块 ID。生成（page/generate）沿用这里的值：生成请求 DTO 可能不带 moduleId，
     * 而模块决定参考页与物料（platformResources.materials）按哪个模块取。
     */
    private String moduleId;

    private String message;

    /** 完整 Plan JSON 文本（Mongo 不直接映射 JsonNode） */
    private String planJson;

    /** 上一版草稿 ID；首次规划为 null */
    private String parentPlanId;

    /** 规划轮次，首次为 1 */
    private Integer round;

    /** 用户补充：[{"question":"...","answer":"..."}] */
    private String answersJson;

    /** 其他补充要求 */
    private String feedback;

    /** 本次实际使用的基线 Plan（用户可能编辑过） */
    private String basePlanJson;

    /** draft / confirmed / rejected / superseded */
    private String status;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private LocalDateTime expiresAt;
}
