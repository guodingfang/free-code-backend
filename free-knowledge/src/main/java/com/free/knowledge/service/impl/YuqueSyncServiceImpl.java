package com.free.knowledge.service.impl;

import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.knowledge.client.yuque.YuqueClient;
import com.free.knowledge.client.yuque.YuqueMarkdownNormalizer;
import com.free.knowledge.config.KnowledgeProperties;
import com.free.knowledge.model.dto.YuqueImportDTO;
import com.free.knowledge.model.dto.YuqueSyncDTO;
import com.free.knowledge.model.vo.ImportResultVO;
import com.free.knowledge.model.vo.SourceDocumentRef;
import com.free.knowledge.model.vo.YuqueStatusVO;
import com.free.knowledge.model.vo.YuqueSyncResultVO;
import com.free.knowledge.service.DocumentService;
import com.free.knowledge.service.DocumentSourceService;
import com.free.knowledge.service.JobService;
import com.free.knowledge.service.YuqueSyncService;
import com.free.knowledge.service.support.KnowledgeConstants;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 语雀知识库同步编排。
 * <p>
 * 与 {@code ConfluenceSyncServiceImpl} 同构：逐篇独立事务、按来源版本跳过、完整同步才归档、
 * Redis 租约互斥。差异在语雀侧的组织方式：
 * <ul>
 *   <li>目录树是<b>平铺</b>的（靠 {@code level} 表达层级），需要自己还原父子关系；</li>
 *   <li>正文只有普通文档能导出 Markdown，数据表 / 电子表格 / 白板必须跳过而不是失败；</li>
 *   <li>正文带内联 HTML，入库前必须归一化（由 {@code DocumentSourceService} 保证）。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class YuqueSyncServiceImpl implements YuqueSyncService {

    private static final int MAX_DETAILS = 50;
    private static final String SYNC_LOCK_PREFIX = "knowledge:yuque:sync:";

    /** 只删自己持有的租约，避免误删其它实例的锁 */
    private static final DefaultRedisScript<Long> RELEASE_SCRIPT = new DefaultRedisScript<>("""
            if redis.call('get', KEYS[1]) == ARGV[1] then
                return redis.call('del', KEYS[1])
            end
            return 0
            """, Long.class);

    private final YuqueClient yuqueClient;
    private final YuqueMarkdownNormalizer normalizer;
    private final DocumentService documentService;
    private final DocumentSourceService documentSourceService;
    private final JobService jobService;
    private final KnowledgeProperties properties;
    private final StringRedisTemplate redisTemplate;

    @Override
    public YuqueStatusVO status() {
        YuqueClient.YuqueStatus status = yuqueClient.status();
        YuqueStatusVO vo = new YuqueStatusVO();
        vo.setEnabled(status.enabled());
        vo.setConfigured(status.configured());
        vo.setReason(status.reason());
        vo.setBaseUrlHost(status.baseUrlHost());
        vo.setAllowedHosts(status.allowedHosts());
        // 只回显配置值，不触发上游解析：本接口承诺「不发起任何上游请求」
        KnowledgeProperties.Yuque config = properties.getYuque();
        vo.setNamespace(blankToNull(config.getNamespace()));
        vo.setTocRootUuid(blankToNull(config.getTocRootUuid()));
        String bookId = config.getBookId();
        if (!isBlank(bookId)) {
            try {
                vo.setBookId(Long.parseLong(bookId.trim()));
            } catch (NumberFormatException ignored) {
                // 配置非法时留 null，由 requireConfigured / resolveBookId 在真正调用时报错
                vo.setBookId(null);
            }
        }
        return vo;
    }

    private String blankToNull(String value) {
        return isBlank(value) ? null : value.trim();
    }

    @Override
    public YuqueSyncResultVO sync(YuqueSyncDTO dto, Long userId, String username) {
        yuqueClient.requireConfigured();
        KnowledgeProperties.Yuque config = properties.getYuque();

        String namespace = dto != null && !isBlank(dto.getNamespace())
                ? dto.getNamespace().trim()
                : config.getNamespace();
        if (isBlank(namespace)) {
            throw new BusinessException(ResultCode.YUQUE_UNAVAILABLE,
                    "语雀未配置 namespace（如 group/bookSlug）");
        }
        String tocRootUuid = dto != null && dto.getTocRootUuid() != null
                ? dto.getTocRootUuid().trim()
                : (config.getTocRootUuid() == null ? "" : config.getTocRootUuid().trim());

        int maxDocs = Math.max(config.getMaxDocsPerSync(), 1);
        int limit = dto == null || dto.getLimit() == null ? Math.min(50, maxDocs) : dto.getLimit();
        if (limit <= 0) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "limit 必须大于 0");
        }
        if (limit > maxDocs) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "limit 不能超过 " + maxDocs + "（knowledge.yuque.max-docs-per-sync）");
        }
        int start = dto == null || dto.getStart() == null ? 0 : dto.getStart();
        if (start < 0) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "start 不能小于 0");
        }
        boolean failFast = dto != null && dto.getFailFast() != null
                ? dto.getFailFast()
                : config.isFailFast();
        boolean archiveMissing = dto != null && Boolean.TRUE.equals(dto.getArchiveMissing());

        String lockToken = acquireLock(namespace);
        if (lockToken == null) {
            throw new BusinessException(ResultCode.CONFLICT,
                    "该语雀知识库已有同步任务正在执行，请稍后重试");
        }
        try {
            long startedAt = System.currentTimeMillis();
            YuqueClient.BookRef book = yuqueClient.resolveBookId();
            Long jobId = jobService.begin(KnowledgeConstants.JOB_YUQUE_SYNC, null,
                    userId, username, dto == null ? null : dto.getModuleId(), null);

            List<YuqueClient.CatalogNode> catalog;
            List<YuqueClient.DocSummary> allDocs;
            try {
                catalog = yuqueClient.listCatalog(book.bookId());
                allDocs = yuqueClient.listDocs(book.bookId());
            } catch (BusinessException e) {
                jobService.fail(jobId, "YUQUE_SYNC_FAILED", e.getMessage(),
                        System.currentTimeMillis() - startedAt);
                throw e;
            }

            Subtree subtree = Subtree.of(catalog, tocRootUuid);
            Map<String, YuqueClient.DocSummary> docBySlug = new HashMap<>();
            for (YuqueClient.DocSummary doc : allDocs) {
                docBySlug.put(doc.slug(), doc);
            }

            // 只保留目录里真实存在、且在子树范围内的普通文档；顺序沿用目录顺序（与左侧目录一致）
            List<Target> targets = new ArrayList<>();
            for (YuqueClient.CatalogNode node : subtree.documents()) {
                if (isBlank(node.slug())) {
                    continue;
                }
                YuqueClient.DocSummary summary = docBySlug.get(node.slug());
                targets.add(new Target(node, summary, subtree.ancestorsOf(node.uuid())));
            }
            int scannedTotal = targets.size();
            int end = Math.min(start + limit, targets.size());
            List<Target> slice = start >= targets.size() ? List.of() : targets.subList(start, end);
            boolean truncated = start + limit < targets.size();

            int created = 0;
            int updated = 0;
            int unchanged = 0;
            int skipped = 0;
            int failed = 0;
            List<String> skips = new ArrayList<>();
            List<String> errors = new ArrayList<>();
            boolean detailsTruncated = false;
            Set<Long> seenDocumentIds = new HashSet<>();

            for (Target target : slice) {
                YuqueClient.CatalogNode node = target.node();
                YuqueClient.DocSummary summary = target.summary();
                String label = node.title() + "(" + node.slug() + ")";
                try {
                    if (summary == null) {
                        skipped++;
                        addDetail(skips, label + ": 目录中存在但文档列表未返回，可能已删除");
                        continue;
                    }
                    if (!summary.isMarkdownExportable()) {
                        // 数据表 / 电子表格 / 白板无法导出 Markdown，属能力边界而非错误
                        skipped++;
                        addDetail(skips, label + ": 格式 " + summary.format() + " 不支持 Markdown 导出");
                        continue;
                    }

                    SourceDocumentRef existing = documentService.findSource(
                            KnowledgeConstants.SOURCE_YUQUE, summary.docId());
                    if (existing != null) {
                        seenDocumentIds.add(existing.documentId());
                        if (!isBlank(summary.contentUpdatedAt())
                                && summary.contentUpdatedAt().equals(existing.sourceVersion())) {
                            if (KnowledgeConstants.STATUS_ARCHIVED.equals(existing.status())) {
                                documentService.reactivate(existing.documentId());
                            }
                            unchanged++;
                            continue;
                        }
                    }

                    YuqueClient.MarkdownResult fetched =
                            yuqueClient.fetchMarkdown(book.namespace(), summary.slug());
                    if (fetched.notMarkdown()) {
                        skipped++;
                        addDetail(skips, label + ": " + fetched.error());
                        continue;
                    }
                    if (fetched.emptyContent()) {
                        // 接口成功但正文为空（纯画板 / 空文档）：不是故障，记跳过而不是失败，
                        // 否则每轮同步都会出现固定的失败数，还会永久阻断 archiveMissing。
                        skipped++;
                        addDetail(skips, label + ": " + fetched.error());
                        continue;
                    }
                    if (!fetched.success()) {
                        throw new BusinessException(ResultCode.YUQUE_UPSTREAM, fetched.error());
                    }
                    String normalized = normalizer.normalize(fetched.markdown());
                    if (!normalizer.hasText(normalized)) {
                        skipped++;
                        addDetail(skips, label + ": 正文为空或只有图片");
                        continue;
                    }

                    Long moduleId = resolveModuleId(dto, target);
                    List<String> tags = resolveTags(dto, target);
                    String docType = dto != null && !isBlank(dto.getDocType())
                            ? dto.getDocType()
                            : inferDocType(summary.title(), target.ancestors());
                    String sensitivity = dto != null && !isBlank(dto.getSensitivity())
                            ? dto.getSensitivity()
                            : config.getDefaultSensitivity();

                    ImportResultVO result = documentSourceService.importYuqueDoc(
                            summary, book.namespace(), normalized, moduleId, docType, tags,
                            sensitivity, false, userId, username);
                    seenDocumentIds.add(result.getDocumentId());
                    if (Boolean.TRUE.equals(result.getUnchanged())) {
                        unchanged++;
                    } else if (existing == null) {
                        created++;
                    } else {
                        updated++;
                    }
                    throttle();
                } catch (RuntimeException e) {
                    failed++;
                    String message = safeMessage(e);
                    log.warn("语雀文档同步失败: slug={}, {}", node.slug(), message);
                    if (errors.size() < MAX_DETAILS) {
                        errors.add(label + ": " + message);
                    } else {
                        detailsTruncated = true;
                    }
                    if (failFast) {
                        jobService.fail(jobId, "YUQUE_SYNC_FAILED", message,
                                System.currentTimeMillis() - startedAt);
                        String progress = "已处理 " + (created + updated + unchanged + skipped + failed)
                                + " 篇：新建 " + created + "、更新 " + updated
                                + "、未变 " + unchanged + "、跳过 " + skipped + "、失败 " + failed;
                        throw new BusinessException(ResultCode.BUSINESS_ERROR,
                                "语雀同步中断（" + progress + "）：" + message);
                    }
                }
            }

            int archived = 0;
            // 只有从头部开始的完整同步才允许归档；带 start 的续扫只覆盖部分文档
            if (archiveMissing && start == 0 && failed == 0 && !truncated) {
                archived = documentService.archiveDocumentsExcept(
                        KnowledgeConstants.SOURCE_YUQUE, book.namespace(), seenDocumentIds);
            }

            long cost = System.currentTimeMillis() - startedAt;
            String stage = failed == 0
                    ? KnowledgeConstants.STAGE_SYNCED
                    : KnowledgeConstants.STAGE_SYNCED_PARTIAL;
            jobService.succeed(jobId, stage, cost);

            YuqueSyncResultVO vo = new YuqueSyncResultVO();
            vo.setNamespace(book.namespace());
            vo.setBookId(book.bookId());
            vo.setTocRootUuid(isBlank(tocRootUuid) ? null : tocRootUuid);
            vo.setScanned(slice.size());
            vo.setTotal(scannedTotal);
            vo.setCreated(created);
            vo.setUpdated(updated);
            vo.setUnchanged(unchanged);
            vo.setSkipped(skipped);
            vo.setFailed(failed);
            vo.setArchived(archived);
            vo.setTruncated(truncated);
            vo.setNextStart(truncated ? end : null);
            vo.setSkips(skips);
            vo.setErrors(errors);
            vo.setDetailsTruncated(detailsTruncated);
            vo.setJobId(jobId);
            vo.setCostMs(cost);
            return vo;
        } finally {
            releaseLock(namespace, lockToken);
        }
    }

    @Override
    public ImportResultVO importOne(YuqueImportDTO dto, Long userId, String username) {
        yuqueClient.requireConfigured();
        if (dto == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "导入参数不能为空");
        }
        KnowledgeProperties.Yuque config = properties.getYuque();

        // docUrl 优先：解析出的 namespace / slug 覆盖请求里的同名字段
        String namespace;
        String slug = dto.getSlug();
        if (!isBlank(dto.getDocUrl())) {
            YuqueClient.DocUrl parsed = yuqueClient.parseDocUrl(dto.getDocUrl());
            namespace = parsed.namespace();
            slug = parsed.slug();
        } else {
            namespace = !isBlank(dto.getNamespace()) ? dto.getNamespace().trim()
                    : (config.getNamespace() == null ? null : config.getNamespace().trim());
        }
        if (isBlank(namespace)) {
            throw new BusinessException(ResultCode.YUQUE_UNAVAILABLE,
                    "语雀未配置 namespace（如 group/bookSlug）");
        }
        boolean hasSlug = !isBlank(slug);
        boolean hasDocId = !isBlank(dto.getDocId());
        if (!hasSlug && !hasDocId) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "请提供 docUrl、slug 或 docId 之一");
        }

        YuqueClient.BookRef book = yuqueClient.resolveBookId(namespace);
        List<YuqueClient.DocSummary> docs = yuqueClient.listDocs(book.bookId());
        YuqueClient.DocSummary target = null;
        for (YuqueClient.DocSummary doc : docs) {
            if (hasDocId && dto.getDocId().trim().equals(doc.docId())) {
                target = doc;
                break;
            }
            if (hasSlug && slug.trim().equals(doc.slug())) {
                target = doc;
                break;
            }
        }
        if (target == null) {
            throw new BusinessException(ResultCode.NOT_FOUND,
                    "语雀文档不存在于 " + namespace + "："
                            + (hasSlug ? slug.trim() : dto.getDocId().trim()));
        }
        if (!target.isMarkdownExportable()) {
            // 单篇导入是显式请求，格式不支持应当报错而不是静默跳过
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "该语雀文档格式为 " + target.format()
                            + "，无法导出 Markdown（仅普通文档支持）；"
                            + "数据表 / 电子表格 / 白板需在语雀侧转换或另存为文档后再导入");
        }

        YuqueClient.MarkdownResult fetched = yuqueClient.fetchMarkdown(book.namespace(), target.slug());
        if (fetched.notMarkdown()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, fetched.error());
        }
        if (fetched.emptyContent()) {
            // 单篇导入是显式请求，空正文要说清楚原因，而不是当成「上游失败」让人反复重试
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "该语雀文档没有可导出的正文（纯画板或未填写内容），无法入库");
        }
        if (!fetched.success()) {
            throw new BusinessException(ResultCode.YUQUE_UPSTREAM, fetched.error());
        }
        String normalized = normalizer.normalize(fetched.markdown());
        if (!normalizer.hasText(normalized)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "语雀文档正文为空或只有图片，无法入库");
        }

        String docType = dto.getDocType() != null && !isBlank(dto.getDocType())
                ? dto.getDocType()
                : inferDocType(target.title(), List.of());
        String sensitivity = dto.getSensitivity() != null && !isBlank(dto.getSensitivity())
                ? dto.getSensitivity()
                : config.getDefaultSensitivity();
        Long moduleId = dto.getModuleId() != null ? dto.getModuleId() : config.getDefaultModuleId();

        return documentSourceService.importYuqueDoc(target, book.namespace(), normalized,
                moduleId, docType, dto.getTags(), sensitivity, true, userId, username);
    }

    // ---------------------------------------------------------------- 取值范围

    /**
     * 子树范围：语雀 catalog 是平铺列表，用 level 还原父子关系后截取目标节点的后代。
     */
    static final class Subtree {

        private final List<YuqueClient.CatalogNode> documents;
        private final Map<String, List<String>> ancestors;

        private Subtree(List<YuqueClient.CatalogNode> documents,
                        Map<String, List<String>> ancestors) {
            this.documents = documents;
            this.ancestors = ancestors;
        }

        static Subtree of(List<YuqueClient.CatalogNode> catalog, String rootUuid) {
            List<YuqueClient.CatalogNode> documents = new ArrayList<>();
            Map<String, List<String>> ancestors = new HashMap<>();
            Deque<YuqueClient.CatalogNode> stack = new ArrayDeque<>();
            boolean restricted = rootUuid != null && !rootUuid.isBlank();
            int rootLevel = -1;
            boolean rootSeen = false;

            for (YuqueClient.CatalogNode node : catalog) {
                int level = node.level();

                if (restricted) {
                    if (!rootSeen) {
                        if (node.uuid().equals(rootUuid)) {
                            rootSeen = true;
                            rootLevel = level;
                            stack.clear();
                            stack.addLast(node);
                        }
                        continue;
                    }
                    // 回到同级或更高层说明子树结束（level 越小层级越高）
                    if (level <= rootLevel) {
                        break;
                    }
                }

                while (!stack.isEmpty() && stack.peekLast().level() >= level) {
                    stack.removeLast();
                }
                ancestors.put(node.uuid(), stack.stream().map(YuqueClient.CatalogNode::title).toList());
                if (node.isDocument()) {
                    documents.add(node);
                }
                stack.addLast(node);
            }
            return new Subtree(documents, ancestors);
        }

        List<YuqueClient.CatalogNode> documents() {
            return documents;
        }

        List<String> ancestorsOf(String uuid) {
            return ancestors.getOrDefault(uuid, List.of());
        }
    }

    private record Target(YuqueClient.CatalogNode node, YuqueClient.DocSummary summary,
                          List<String> ancestors) {
    }

    // ---------------------------------------------------------------- 元数据推断

    /**
     * 文档类型推断。顺序有讲究：「需求规格说明书」必须优先于「设计」，
     * 否则「XX系统产品设计方案」会被归到 design 而「需求规格说明书」里的设计章节不会影响它。
     */
    static String inferDocType(String title, List<String> ancestors) {
        String text = ((title == null ? "" : title) + " " + String.join(" ", ancestors)).toLowerCase(Locale.ROOT);
        if (text.contains("需求")) {
            return KnowledgeConstants.DOC_TYPE_REQUIREMENT;
        }
        if (text.contains("技术方案") || text.contains("设计") || text.contains("架构")) {
            return "design";
        }
        if (text.contains("计算") || text.contains("指标") || text.contains("公式")
                || text.contains("算例")) {
            return "metric";
        }
        return "other";
    }

    /**
     * 标签：调用方给的 + 目录层级里的关键分组。
     * 取根分组、根下一级（省份）、直接父级三层，去重后最多 3 个，避免标签爆炸。
     */
    private List<String> resolveTags(YuqueSyncDTO dto, Target target) {
        LinkedHashSet<String> tags = new LinkedHashSet<>();
        if (dto != null && dto.getTags() != null) {
            for (String raw : dto.getTags()) {
                if (raw == null) {
                    continue;
                }
                for (String part : raw.split("[,，]")) {
                    String tag = part.trim();
                    if (!tag.isEmpty()) {
                        tags.add(tag);
                    }
                }
            }
        }
        List<String> chain = target.ancestors();
        if (!chain.isEmpty()) {
            tags.add(chain.get(0));
        }
        if (chain.size() > 1) {
            tags.add(chain.get(1));
        }
        if (chain.size() > 2) {
            tags.add(chain.get(chain.size() - 1));
        }
        List<String> result = new ArrayList<>(tags);
        return result.size() > 5 ? new ArrayList<>(result.subList(0, 5)) : result;
    }

    private Long resolveModuleId(YuqueSyncDTO dto, Target target) {
        if (dto != null && dto.getModuleId() != null) {
            return dto.getModuleId();
        }
        KnowledgeProperties.Yuque config = properties.getYuque();
        Map<String, Long> moduleMap = config.getModuleMap();
        if (moduleMap != null && !moduleMap.isEmpty()) {
            for (String ancestor : target.ancestors()) {
                Long mapped = moduleMap.get(ancestor);
                if (mapped != null) {
                    return mapped;
                }
            }
        }
        return config.getDefaultModuleId();
    }

    // ---------------------------------------------------------------- 基础设施

    private void throttle() {
        int interval = properties.getYuque().getRequestIntervalMs();
        if (interval <= 0) {
            return;
        }
        try {
            Thread.sleep(interval);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void addDetail(List<String> target, String message) {
        if (target.size() < MAX_DETAILS) {
            target.add(message);
        }
    }

    /**
     * 获取知识库级同步租约。
     *
     * @return 持有租约的 token；被其它请求占用返回 {@code null}；
     *         Redis 异常返回空串（fail-open，继续执行但不释放）
     */
    private String acquireLock(String namespace) {
        String token = UUID.randomUUID().toString();
        Duration ttl = properties.getYuque().getSyncLockTtl();
        if (ttl == null || ttl.isZero() || ttl.isNegative()) {
            ttl = Duration.ofMinutes(30);
        }
        try {
            Boolean acquired = redisTemplate.opsForValue()
                    .setIfAbsent(SYNC_LOCK_PREFIX + namespace, token, ttl);
            return Boolean.TRUE.equals(acquired) ? token : null;
        } catch (RuntimeException e) {
            log.warn("语雀同步获取 Redis 租约失败，继续执行: {}", e.getMessage());
            return "";
        }
    }

    private void releaseLock(String namespace, String token) {
        if (token == null || token.isEmpty()) {
            return;
        }
        try {
            redisTemplate.execute(RELEASE_SCRIPT, List.of(SYNC_LOCK_PREFIX + namespace), token);
        } catch (RuntimeException e) {
            log.debug("释放语雀同步租约失败（等待 TTL 过期）: {}", e.getMessage());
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
