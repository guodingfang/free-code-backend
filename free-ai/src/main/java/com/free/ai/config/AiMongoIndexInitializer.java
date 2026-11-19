package com.free.ai.config;

import com.free.ai.model.document.AiConversationDoc;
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
            log.info("free-ai Mongo 索引检查完成");
        } catch (Exception e) {
            log.warn("free-ai Mongo 索引初始化失败，服务继续启动: {}", e.getMessage());
        }
    }
}
