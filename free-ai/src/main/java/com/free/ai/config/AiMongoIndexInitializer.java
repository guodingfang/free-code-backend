package com.free.ai.config;

import com.free.ai.model.document.AiConversationDoc;
import com.free.ai.model.document.AiGenMetric;
import com.free.ai.model.document.AiGenSample;
import com.free.ai.model.document.AiQualityCandidate;
import com.free.ai.model.document.AiQualityItem;
import com.free.ai.model.document.AiImageDoc;
import com.free.ai.model.document.AiMessageDoc;
import com.free.ai.model.document.AiPageDraftDoc;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 显式建索引（spring.data.mongodb.auto-index-creation=false）。
 * Mongo 不可用时只告警，不阻塞服务启动；后续重建索引需要重启。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "ai.mongo", name = "ensure-indexes", havingValue = "true", matchIfMissing = true)
public class AiMongoIndexInitializer implements ApplicationRunner {

    private final MongoTemplate mongoTemplate;

    @Override
    public void run(ApplicationArguments args) {
        try {
            mongoTemplate.indexOps(AiConversationDoc.class).ensureIndex(
                    new Index().on("userId", Sort.Direction.ASC)
                            .on("deleted", Sort.Direction.ASC)
                            .on("lastMessageAt", Sort.Direction.DESC));
            mongoTemplate.indexOps(AiConversationDoc.class).ensureIndex(
                    new Index().on("userId", Sort.Direction.ASC)
                            .on("pageId", Sort.Direction.ASC)
                            .on("lastMessageAt", Sort.Direction.DESC));
            mongoTemplate.indexOps(AiMessageDoc.class).ensureIndex(
                    new Index().on("conversationId", Sort.Direction.ASC)
                            .on("createdAt", Sort.Direction.ASC));
            mongoTemplate.indexOps(AiPageDraftDoc.class).ensureIndex(
                    new Index().on("userId", Sort.Direction.ASC)
                            .on("createdAt", Sort.Direction.DESC));
            mongoTemplate.indexOps(AiPageDraftDoc.class).ensureIndex(
                    new Index().on("expiresAt", Sort.Direction.ASC).expire(Duration.ZERO));
            // AI 参考图：过期自动清理；查询按 (userId, id) 走 ACL，故建 userId 索引
            mongoTemplate.indexOps(AiImageDoc.class).ensureIndex(
                    new Index().on("userId", Sort.Direction.ASC)
                            .on("createdAt", Sort.Direction.DESC));
            mongoTemplate.indexOps(AiImageDoc.class).ensureIndex(
                    new Index().on("expiresAt", Sort.Direction.ASC).expire(Duration.ZERO));

            // 生成指标：增长看板与采用率上报的高频只读查询。
            // 这张表"每次生成写一条"，长期只增；没有索引就是全表扫。
            // 采用率上报每次保存页面都会按 messageId 反查（findFirstByMessageId）。
            mongoTemplate.indexOps(AiGenMetric.class).ensureIndex(
                    new Index().on("messageId", Sort.Direction.ASC).named("idx_metric_message_id"));
            mongoTemplate.indexOps(AiGenMetric.class).ensureIndex(
                    new Index().on("traceId", Sort.Direction.ASC).named("idx_metric_trace_id"));
            mongoTemplate.indexOps(AiGenMetric.class).ensureIndex(
                    new Index().on("conversationId", Sort.Direction.ASC).named("idx_metric_conversation"));
            // 看板按时间窗取最近 N 条并倒序，这个最关键
            mongoTemplate.indexOps(AiGenMetric.class).ensureIndex(
                    new Index().on("createdAt", Sort.Direction.DESC).named("idx_metric_created"));
            // 聚合时按 source 排除评测流量、按 scene 过滤页面场景
            mongoTemplate.indexOps(AiGenMetric.class).ensureIndex(
                    new Index().on("source", Sort.Direction.ASC)
                            .on("createdAt", Sort.Direction.DESC).named("idx_metric_source_created"));
            // 规则挖取：按「组件+属性」签名聚簇，签名是数组 → 多键索引
            mongoTemplate.indexOps(AiGenMetric.class).ensureIndex(
                    new Index().on("issueSignatures", Sort.Direction.ASC)
                            .named("idx_metric_issue_signature"));
            // 效果回写：按注入的规则 id 分组，比较注入组 / 未注入组
            mongoTemplate.indexOps(AiGenMetric.class).ensureIndex(
                    new Index().on("lessonIds", Sort.Direction.ASC)
                            .named("idx_metric_lesson"));

            // 质量项台账：dedupKey 必须唯一（重复插入会让队列变噪音，且人去重比写一条贵）
            mongoTemplate.indexOps(AiQualityItem.class).ensureIndex(
                    new Index().on("dedupKey", Sort.Direction.ASC)
                            .unique().named("uq_item_dedup"));
            // 列表主查询按 (status, type) 与 (status, source) 过滤
            mongoTemplate.indexOps(AiQualityItem.class).ensureIndex(
                    new Index().on("status", Sort.Direction.ASC).named("idx_item_status"));
            mongoTemplate.indexOps(AiQualityItem.class).ensureIndex(
                    new Index().on("type", Sort.Direction.ASC).named("idx_item_type"));
            mongoTemplate.indexOps(AiQualityItem.class).ensureIndex(
                    new Index().on("source", Sort.Direction.ASC).named("idx_item_source"));
            // 生效项选集按 status 后按 createdAt 倒序取
            mongoTemplate.indexOps(AiQualityItem.class).ensureIndex(
                    new Index().on("status", Sort.Direction.ASC)
                            .on("createdAt", Sort.Direction.DESC).named("idx_item_status_created"));

            // ---- 协作样本（AI 初稿 → 人最终版）：评测与自成长共用的原料
            // dedupKey 必须唯一：同一次生成保存到同一页面多次是"反复修改同一协作"，
            // 只保留最新，否则同一份 diff 会被反复挖成多条规则
            mongoTemplate.indexOps(AiGenSample.class).ensureIndex(
                    new Index().on("dedupKey", Sort.Direction.ASC)
                            .unique().named("uq_sample_dedup"));
            // 候选去重按 promptHash（同一需求反复编辑只出一条候选）
            mongoTemplate.indexOps(AiGenSample.class).ensureIndex(
                    new Index().on("promptHash", Sort.Direction.ASC).named("idx_sample_prompt"));
            // 候选生成按 (source, status) 扫：只读真实流量、只取未处理的
            mongoTemplate.indexOps(AiGenSample.class).ensureIndex(
                    new Index().on("source", Sort.Direction.ASC)
                            .on("status", Sort.Direction.ASC).named("idx_sample_source_status"));
            // 发布回调按 pageId 反查该页面的全部样本
            mongoTemplate.indexOps(AiGenSample.class).ensureIndex(
                    new Index().on("pageId", Sort.Direction.ASC).named("idx_sample_page"));
            mongoTemplate.indexOps(AiGenSample.class).ensureIndex(
                    new Index().on("createdAt", Sort.Direction.DESC).named("idx_sample_created"));

            // ---- 候选题
            mongoTemplate.indexOps(AiQualityCandidate.class).ensureIndex(
                    new Index().on("promptHash", Sort.Direction.ASC).named("idx_candidate_prompt"));
            // pageId 是「一个页面最多一道题」的判重键，必须能快速反查
            mongoTemplate.indexOps(AiQualityCandidate.class).ensureIndex(
                    new Index().on("pageId", Sort.Direction.ASC).named("idx_candidate_page"));
            mongoTemplate.indexOps(AiQualityCandidate.class).ensureIndex(
                    new Index().on("status", Sort.Direction.ASC).named("idx_candidate_status"));
            mongoTemplate.indexOps(AiQualityCandidate.class).ensureIndex(
                    new Index().on("sampleId", Sort.Direction.ASC).named("idx_candidate_sample"));

            log.info("free-ai Mongo 索引检查完成");
        } catch (Exception e) {
            log.warn("free-ai Mongo 索引初始化失败，服务继续启动: {}", e.getMessage());
        }
    }
}
