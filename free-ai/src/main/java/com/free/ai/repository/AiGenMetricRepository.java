package com.free.ai.repository;

import com.free.ai.model.document.AiGenMetric;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface AiGenMetricRepository extends MongoRepository<AiGenMetric, String> {

    List<AiGenMetric> findByCreatedAtAfter(LocalDateTime after);

    /**
     * 窗口内的生成记录，按时间倒序。
     * <p>
     * 给「记忆最近命中」（{@code ai_quality_items/usages}）用：记忆有没有被用上
     * 记在 {@code lessonIds} 里，必须能按时间倒序翻出最近的几次。
     */
    List<AiGenMetric> findByCreatedAtAfterOrderByCreatedAtDesc(LocalDateTime after);

    List<AiGenMetric> findTop2000ByCreatedAtAfterOrderByCreatedAtAsc(LocalDateTime after);

    long countByCreatedAtAfter(LocalDateTime after);

    /**
     * 按助手消息定位一次生成的观测点。
     * <p>
     * 采用率上报走这条：前端保存页面时手里只有 messageId，
     * 必须能反查到"那次生成当时的指标"，否则采用就挂不到质量上。
     * <p>
     * 方法名 2026-11-26 由 {@code findFirstByAssistantMessageId} 统一为
     * {@code findFirstByMessageId}（派生查询直接映射字段名，字段改名必须同步）。
     */
    Optional<AiGenMetric> findFirstByMessageId(String messageId);

    /** 采集要取错误数/警示数/来源，按消息定位（同一消息理论上只有一条，取最新更稳） */
    List<AiGenMetric> findByMessageIdOrderByCreatedAtDesc(String messageId);

    /** 采用回写失败时按会话兜底（前端可能只传了 conversationId） */
    List<AiGenMetric> findByConversationIdOrderByCreatedAtDesc(String conversationId);

    /**
     * 按上游追踪 id 定位（Agent 场景）。
     * <p>
     * 取**最新一条**：一次 Agent 运行可能有 plan / generate / repair 多次观测，
     * 用户采纳的是最后一版页面，对应最后一次生成。
     */
    List<AiGenMetric> findByTraceIdOrderByCreatedAtDesc(String traceId);

    /**
     * 按页面反查它的生成记录（最新在前）。
     * <p>
     * <b>为什么需要它</b>：人点「登记为考题」时只知道 pageId。如果这个页面是
     * AI 生成后人工改的，它其实**有初稿**，必须先找到那次生成的 messageId
     * 才能算出 diff。原来这条路径直接把 {@code aiFacts} 置空，把
     * 「agent 生成 + 人改」误判成「纯手搭」，界面上就显示「无 AI 初稿可比」。
     * <p>
     * 取最新一条：页面被改过多次时，最终版对应**最后一次**生成。
     */
    List<AiGenMetric> findByPageIdOrderByCreatedAtDesc(String pageId);
}
