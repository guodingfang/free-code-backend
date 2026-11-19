package com.free.knowledge.task;

import com.free.knowledge.config.KnowledgeProperties;
import com.free.knowledge.model.dto.YuqueSyncDTO;
import com.free.knowledge.model.vo.YuqueSyncResultVO;
import com.free.knowledge.service.YuqueSyncService;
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
 * 语雀定时增量同步。
 * <p>
 * 默认关闭（{@code knowledge.yuque.auto-sync.enabled=false}）：语雀内容是外部数据，
 * 先手动跑通一轮、确认切块与检索质量，再打开定时以免把问题数据持续灌进知识库。
 * <p>
 * 增量靠语雀的 {@code content_updated_at}：版本未变时不拉正文。多实例用 Redis 租约互斥，
 * Redis 不可用时 fail-open（宁可重复执行，也不停掉自动同步）。
 * <p>
 * 不归档：定时任务无法保证「完整同步」，误归档会隐藏文档。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class YuqueAutoSyncTask {

    private static final String LOCK_KEY = "knowledge:yuque:auto:lock";

    /** 只删自己持有的租约，避免误删其它实例的锁 */
    private static final DefaultRedisScript<Long> RELEASE_SCRIPT = new DefaultRedisScript<>("""
            if redis.call('get', KEYS[1]) == ARGV[1] then
                return redis.call('del', KEYS[1])
            end
            return 0
            """, Long.class);

    private final YuqueSyncService yuqueSyncService;
    private final KnowledgeProperties properties;
    private final StringRedisTemplate redisTemplate;

    @Scheduled(
            fixedDelayString = "#{@knowledgeProperties.yuque.autoSync.interval.toMillis()}",
            initialDelayString = "#{@knowledgeProperties.yuque.autoSync.initialDelay.toMillis()}")
    public void run() {
        KnowledgeProperties.Yuque config = properties.getYuque();
        KnowledgeProperties.Yuque.AutoSync auto = config.getAutoSync();
        if (auto == null || !auto.isEnabled()) {
            return;
        }
        if (!config.isEnabled()) {
            log.debug("语雀自动同步跳过：语雀未启用");
            return;
        }

        String token = acquire();
        if (token == null) {
            log.debug("语雀自动同步跳过：其它实例持有租约");
            return;
        }
        try {
            YuqueSyncDTO dto = new YuqueSyncDTO();
            dto.setArchiveMissing(false);
            YuqueSyncResultVO result = yuqueSyncService.sync(dto, null, "yuque-auto-sync");
            if (result == null) {
                return;
            }
            log.info("语雀自动同步完成: namespace={}, 扫描={}, 新建={}, 更新={}, 未变={}, "
                            + "跳过={}, 失败={}, 截断={}, 耗时={}ms",
                    result.getNamespace(), result.getScanned(), result.getCreated(),
                    result.getUpdated(), result.getUnchanged(), result.getSkipped(),
                    result.getFailed(), result.getTruncated(), result.getCostMs());
            if (Boolean.TRUE.equals(result.getTruncated())) {
                log.warn("语雀自动同步被 limit 截断，剩余文档需提高 max-docs-per-sync 或手动续扫");
            }
        } catch (RuntimeException e) {
            // 定时任务不向上抛：下一轮会重试，异常栈只写日志
            log.warn("语雀自动同步失败: {}", e.getMessage());
        } finally {
            release(token);
        }
    }

    /**
     * @return 持有租约的 token；被占用返回 {@code null}；Redis 异常返回空串（fail-open）
     */
    private String acquire() {
        String token = UUID.randomUUID().toString();
        Duration ttl = properties.getYuque().getSyncLockTtl();
        if (ttl == null || ttl.isZero() || ttl.isNegative()) {
            ttl = Duration.ofMinutes(30);
        }
        try {
            Boolean acquired = redisTemplate.opsForValue().setIfAbsent(LOCK_KEY, token, ttl);
            return Boolean.TRUE.equals(acquired) ? token : null;
        } catch (RuntimeException e) {
            log.warn("语雀自动同步获取 Redis 租约失败，继续执行: {}", e.getMessage());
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
            log.debug("释放语雀自动同步租约失败（等待 TTL 过期）: {}", e.getMessage());
        }
    }
}
