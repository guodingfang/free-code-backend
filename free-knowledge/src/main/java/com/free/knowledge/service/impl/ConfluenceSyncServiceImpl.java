package com.free.knowledge.service.impl;

import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.knowledge.client.confluence.ConfluenceClient;
import com.free.knowledge.config.KnowledgeProperties;
import com.free.knowledge.model.dto.ConfluenceSyncDTO;
import com.free.knowledge.model.vo.ConfluenceSyncResultVO;
import com.free.knowledge.model.vo.ImportResultVO;
import com.free.knowledge.model.vo.SourceDocumentRef;
import com.free.knowledge.service.ConfluenceSyncService;
import com.free.knowledge.service.DocumentService;
import com.free.knowledge.service.DocumentSourceService;
import com.free.knowledge.service.JobService;
import com.free.knowledge.service.support.KnowledgeConstants;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Confluence 空间同步编排。
 * <p>
 * 逐页处理、独立事务；页面版本未变时跳过正文拉取。
 * 只有「完整同步」（无 label、未截断、无失败）且 archiveMissing=true 时才归档缺失页面。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ConfluenceSyncServiceImpl implements ConfluenceSyncService {

    private static final int MAX_ERRORS = 50;
    private static final String SYNC_LOCK_PREFIX = "knowledge:confluence:sync:";

    /** 只删自己持有的租约，避免误删其它实例的锁 */
    private static final DefaultRedisScript<Long> RELEASE_SCRIPT = new DefaultRedisScript<>("""
            if redis.call('get', KEYS[1]) == ARGV[1] then
                return redis.call('del', KEYS[1])
            end
            return 0
            """, Long.class);

    private final ConfluenceClient confluenceClient;
    private final DocumentService documentService;
    private final DocumentSourceService documentSourceService;
    private final JobService jobService;
    private final KnowledgeProperties properties;
    private final StringRedisTemplate redisTemplate;

    @Override
    public ConfluenceSyncResultVO sync(ConfluenceSyncDTO dto, Long userId, String username) {
        confluenceClient.requireConfigured();
        String spaceKey = dto.getSpaceKey() == null ? "" : dto.getSpaceKey().trim();
        String label = dto.getLabel() == null ? null : dto.getLabel().trim();
        int maxPages = Math.max(properties.getConfluence().getMaxPagesPerSync(), 1);
        int limit = dto.getLimit() == null ? Math.min(50, maxPages) : dto.getLimit();
        if (limit <= 0) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "limit 必须大于 0");
        }
        if (limit > maxPages) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "limit 不能超过 " + maxPages + "（knowledge.confluence.max-pages-per-sync）");
        }
        int start = dto.getStart() == null ? 0 : dto.getStart();
        if (start < 0) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "start 不能小于 0");
        }
        boolean failFast = dto.getFailFast() != null
                ? dto.getFailFast()
                : properties.getConfluence().isFailFast();
        boolean archiveMissing = Boolean.TRUE.equals(dto.getArchiveMissing());
        boolean recordPageJobs = properties.getConfluence().isRecordPageJobs();

        // 同一空间同一时间只允许一轮同步；Redis 不可用时 fail-open（与项目其它租约一致）
        String lockToken = acquireLock(spaceKey);
        if (lockToken == null) {
            throw new BusinessException(ResultCode.CONFLICT,
                    "该空间已有同步任务正在执行，请稍后重试");
        }
        try {
            long startedAt = System.currentTimeMillis();
            Long jobId = jobService.begin(KnowledgeConstants.JOB_CONFLUENCE_SYNC, null,
                    userId, username, dto.getModuleId(), null);

            ConfluenceClient.PageListResult listed =
                    confluenceClient.listPages(spaceKey, label, limit, start);
            if (!listed.success()) {
                jobService.fail(jobId, "CONFLUENCE_SYNC_FAILED", listed.error(),
                        System.currentTimeMillis() - startedAt);
                throw new BusinessException(ResultCode.CONFLUENCE_UPSTREAM,
                        "Confluence 列表拉取失败：" + listed.error());
            }

            int created = 0;
            int updated = 0;
            int unchanged = 0;
            int failed = 0;
            List<String> errors = new ArrayList<>();
            boolean errorsTruncated = false;
            Set<Long> seenDocumentIds = new HashSet<>();

            for (ConfluenceClient.ConfluencePageSummary summary : listed.pages()) {
                try {
                    SourceDocumentRef existing = documentService.findSource(
                            KnowledgeConstants.SOURCE_CONFLUENCE, summary.pageId());
                    if (existing != null) {
                        seenDocumentIds.add(existing.documentId());
                        if (summary.version() > 0
                                && String.valueOf(summary.version()).equals(existing.sourceVersion())) {
                            // 页面重新出现但版本未变：不拉正文，但归档状态需要恢复
                            if (KnowledgeConstants.STATUS_ARCHIVED.equals(existing.status())) {
                                documentService.reactivate(existing.documentId());
                            }
                            unchanged++;
                            continue;
                        }
                    }
                    ConfluenceClient.PageFetchResult fetched =
                            confluenceClient.fetchPage(summary.pageId());
                    if (!fetched.success()) {
                        throw new BusinessException(ResultCode.CONFLUENCE_UPSTREAM, fetched.error());
                    }
                    ImportResultVO result = documentSourceService.importConfluencePage(
                            fetched.page(), dto.getModuleId(), dto.getDocType(), dto.getTags(),
                            dto.getSensitivity(), recordPageJobs, userId, username);
                    seenDocumentIds.add(result.getDocumentId());
                    if (Boolean.TRUE.equals(result.getUnchanged())) {
                        unchanged++;
                    } else if (existing == null) {
                        created++;
                    } else {
                        updated++;
                    }
                } catch (RuntimeException e) {
                    failed++;
                    String message = safeMessage(e);
                    log.warn("Confluence 页面同步失败: pageId={}, {}", summary.pageId(), message);
                    if (errors.size() < MAX_ERRORS) {
                        errors.add(summary.pageId() + ": " + message);
                    } else {
                        errorsTruncated = true;
                    }
                    if (failFast) {
                        jobService.fail(jobId, "CONFLUENCE_SYNC_FAILED", message,
                                System.currentTimeMillis() - startedAt);
                        String progress = "已处理 " + (created + updated + unchanged + failed)
                                + " 页：新建 " + created + "、更新 " + updated
                                + "、未变 " + unchanged + "、失败 " + failed;
                        throw new BusinessException(ResultCode.BUSINESS_ERROR,
                                "Confluence 同步中断（" + progress + "）：" + message);
                    }
                }
            }

            int archived = 0;
            // 只有从空间头部开始的完整同步才允许归档；带 start 的续扫只覆盖部分页面
            if (archiveMissing && start == 0 && failed == 0 && !listed.hasMore()
                    && isBlank(label)) {
                archived = documentService.archiveDocumentsExcept(
                        KnowledgeConstants.SOURCE_CONFLUENCE, spaceKey, seenDocumentIds);
            }

            long cost = System.currentTimeMillis() - startedAt;
            String stage = failed == 0
                    ? KnowledgeConstants.STAGE_SYNCED
                    : KnowledgeConstants.STAGE_SYNCED_PARTIAL;
            jobService.succeed(jobId, stage, cost);

            ConfluenceSyncResultVO vo = new ConfluenceSyncResultVO();
            vo.setSpaceKey(spaceKey);
            vo.setScanned(listed.pages().size());
            vo.setCreated(created);
            vo.setUpdated(updated);
            vo.setUnchanged(unchanged);
            vo.setFailed(failed);
            vo.setArchived(archived);
            vo.setTruncated(listed.hasMore());
            vo.setNextStart(listed.nextStart());
            vo.setErrors(errors);
            vo.setErrorsTruncated(errorsTruncated);
            vo.setJobId(jobId);
            vo.setCostMs(cost);
            return vo;
        } finally {
            releaseLock(spaceKey, lockToken);
        }
    }

    /**
     * 获取空间级同步租约。
     *
     * @return 持有租约的 token；被其它请求占用返回 {@code null}；
     *         Redis 异常返回空串（fail-open，继续执行但不释放）
     */
    private String acquireLock(String spaceKey) {
        String token = UUID.randomUUID().toString();
        Duration ttl = properties.getConfluence().getSyncLockTtl();
        if (ttl == null || ttl.isZero() || ttl.isNegative()) {
            ttl = Duration.ofMinutes(30);
        }
        try {
            Boolean acquired = redisTemplate.opsForValue()
                    .setIfAbsent(SYNC_LOCK_PREFIX + spaceKey, token, ttl);
            return Boolean.TRUE.equals(acquired) ? token : null;
        } catch (RuntimeException e) {
            log.warn("Confluence 同步获取 Redis 租约失败，继续执行: {}", e.getMessage());
            return "";
        }
    }

    private void releaseLock(String spaceKey, String token) {
        if (token == null || token.isEmpty()) {
            return;
        }
        try {
            redisTemplate.execute(RELEASE_SCRIPT, List.of(SYNC_LOCK_PREFIX + spaceKey), token);
        } catch (RuntimeException e) {
            log.debug("释放 Confluence 同步租约失败（等待 TTL 过期）: {}", e.getMessage());
        }
    }

    private String safeMessage(RuntimeException e) {
        String message = e instanceof BusinessException ? e.getMessage() : "处理失败";
        if (message == null || message.isBlank()) {
            message = "处理失败";
        }
        String clean = message.replaceAll("\\s+", " ").trim();
        return clean.length() > 200 ? clean.substring(0, 200) : clean;
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
