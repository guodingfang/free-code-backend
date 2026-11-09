package com.free.knowledge.task;

import com.free.knowledge.config.KnowledgeProperties;
import com.free.knowledge.model.vo.EmbeddingRebuildResultVO;
import com.free.knowledge.service.EmbeddingService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

/**
 * 阶段 2：定时增量向量化（方案 C）。
 * <p>
 * 只补当前版本、未 embedded 或失败 / 模型维度不一致的切块，不阻塞导入与重建索引。
 * 多实例用 Redis 租约互斥；Redis 不可用时 fail-open（宁可重复执行，也不停掉自动向量化）。
 * embedding / Qdrant 未配置或不可达时直接跳过，不影响 keyword 检索。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EmbeddingAutoTask {

    private static final String LOCK_KEY = "knowledge:embedding:auto:lock";

    /** 只删自己持有的租约，避免误删其它实例的锁 */
    private static final DefaultRedisScript<Long> RELEASE_SCRIPT = new DefaultRedisScript<>("""
            if redis.call('get', KEYS[1]) == ARGV[1] then
                return redis.call('del', KEYS[1])
            end
            return 0
            """, Long.class);

    private final EmbeddingService embeddingService;
    private final KnowledgeProperties properties;
    private final StringRedisTemplate redisTemplate;

    @Scheduled(
            fixedDelayString = "#{@knowledgeProperties.embedding.auto.interval.toMillis()}",
            initialDelayString = "#{@knowledgeProperties.embedding.auto.initialDelay.toMillis()}")
    public void run() {
        KnowledgeProperties.Embedding.Auto auto = properties.getEmbedding().getAuto();
        if (auto == null || !auto.isEnabled()) {
            return;
        }

        String token = acquire(auto);
        if (token == null) {
            log.debug("embedding 自动任务跳过：其它实例持有租约");
            return;
        }
        try {
            EmbeddingRebuildResultVO result = embeddingService.autoRun();
            if (result == null) {
                return;
            }
            if (result.getFailed() != null && result.getFailed() > 0) {
                log.warn("embedding 自动任务部分失败: scanned={}, embedded={}, failed={}, message={}",
                        result.getScanned(), result.getEmbedded(), result.getFailed(),
                        result.getMessage());
            } else {
                log.info("embedding 自动任务完成: scanned={}, embedded={}, latency={}ms",
                        result.getScanned(), result.getEmbedded(), result.getLatencyMs());
            }
        } catch (RuntimeException e) {
            // 失败块已标记 failed，下一轮会重新选中；这里只记录，不抛出
            log.warn("embedding 自动任务执行失败（下一轮重试）: {}", e.getMessage());
        } finally {
            release(token);
        }
    }

    /**
     * 获取多实例互斥租约。
     *
     * @return 持有租约的 token；被其它实例占用返回 {@code null}；
     *         Redis 异常返回空串（fail-open，继续执行但不释放）
     */
    private String acquire(KnowledgeProperties.Embedding.Auto auto) {
        String token = UUID.randomUUID().toString();
        try {
            Duration ttl = auto.getLockTtl() == null ? Duration.ofMinutes(10) : auto.getLockTtl();
            Boolean acquired = redisTemplate.opsForValue().setIfAbsent(LOCK_KEY, token, ttl);
            return Boolean.TRUE.equals(acquired) ? token : null;
        } catch (RuntimeException e) {
            log.warn("embedding 自动任务获取 Redis 租约失败，按单实例继续: {}", e.getMessage());
            return "";
        }
    }

    private void release(String token) {
        if (token == null || token.isEmpty()) {
            return;
        }
        try {
            redisTemplate.execute(RELEASE_SCRIPT, List.of(LOCK_KEY), token);
        } catch (RuntimeException e) {
            log.debug("释放 embedding 自动任务租约失败（等待 TTL 过期）: {}", e.getMessage());
        }
    }
}
