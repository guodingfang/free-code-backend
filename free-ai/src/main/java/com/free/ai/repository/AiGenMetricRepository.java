package com.free.ai.repository;

import com.free.ai.model.document.AiGenMetric;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface AiGenMetricRepository extends MongoRepository<AiGenMetric, String> {

    List<AiGenMetric> findByCreatedAtAfter(LocalDateTime after);

    List<AiGenMetric> findTop2000ByCreatedAtAfterOrderByCreatedAtAsc(LocalDateTime after);

    long countByCreatedAtAfter(LocalDateTime after);

    /**
     * 按 assistant 消息定位一次生成的观测点。
     * <p>
     * 采用率上报走这条：前端保存页面时手里只有 messageId，
     * 必须能反查到"那次生成当时的指标"，否则采用就挂不到质量上。
     */
    Optional<AiGenMetric> findFirstByAssistantMessageId(String assistantMessageId);

    /** 采用回写失败时按会话兜底（前端可能只传了 conversationId） */
    List<AiGenMetric> findByConversationIdOrderByCreatedAtDesc(String conversationId);

    /**
     * 按上游追踪 id 定位（Agent 场景）。
     * <p>
     * 取**最新一条**：一次 Agent 运行可能有 plan / generate / repair 多次观测，
     * 用户采纳的是最后一版页面，对应最后一次生成。
     */
    List<AiGenMetric> findByTraceIdOrderByCreatedAtDesc(String traceId);
}
