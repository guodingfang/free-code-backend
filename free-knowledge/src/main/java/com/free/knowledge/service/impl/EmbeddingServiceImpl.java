package com.free.knowledge.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.knowledge.client.embedding.EmbeddingClient;
import com.free.knowledge.client.qdrant.QdrantClient;
import com.free.knowledge.config.KnowledgeProperties;
import com.free.knowledge.mapper.RqChunkMapper;
import com.free.knowledge.model.dto.EmbeddingRebuildDTO;
import com.free.knowledge.model.entity.RqChunk;
import com.free.knowledge.model.projection.EmbedCandidate;
import com.free.knowledge.model.vo.EmbeddingProbeVO;
import com.free.knowledge.model.vo.EmbeddingRebuildResultVO;
import com.free.knowledge.model.vo.EmbeddingStatusVO;
import com.free.knowledge.service.EmbeddingService;
import com.free.knowledge.service.JobService;
import com.free.knowledge.service.support.KnowledgeConstants;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * embedding 状态、探测与批量重建。
 * <p>
 * 状态接口只读 MySQL，不访问上游；探测接口会真实消耗一次 embedding 调用；
 * rebuild 是同步有界任务，失败只标记当前批，不阻断其余批次与文档导入。
 * autoRun 是阶段 2 的定时增量任务，与 rebuild 共用同一套批处理逻辑。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EmbeddingServiceImpl implements EmbeddingService {

    /** 固定短文本，避免探测接口被用来提交任意输入 */
    private static final String PROBE_TEXT = "知识库向量检索能力探测：电力交易中长期分析。";

    private static final int MAX_ERROR_CHARS = 500;

    /** 自动任务在 rq_job.username 中留痕，便于 jobs/list 区分人工与定时执行 */
    private static final String AUTO_USERNAME = "auto";

    private final EmbeddingClient embeddingClient;
    private final QdrantClient qdrantClient;
    private final KnowledgeProperties properties;
    private final RqChunkMapper chunkMapper;
    private final JobService jobService;

    /** 本实例最近一次自动任务结果；仅用于 status 展示，重启后清空 */
    private volatile AutoRunSnapshot lastAutoRun;

    @Override
    public EmbeddingStatusVO status() {
        KnowledgeProperties.Embedding config = properties.getEmbedding();
        KnowledgeProperties.Embedding.Auto auto = config.getAuto();
        AutoRunSnapshot last = lastAutoRun;
        return EmbeddingStatusVO.builder()
                .enabled(config.isEnabled())
                .configured(embeddingClient.isConfigured())
                .model(config.getModel())
                .dimension(config.getDimension())
                .chunkTotal(chunkMapper.selectCount(null))
                .embedded(countByStatus(KnowledgeConstants.EMBEDDING_EMBEDDED))
                .pending(countByStatus(KnowledgeConstants.EMBEDDING_PENDING))
                .failed(countByStatus(KnowledgeConstants.EMBEDDING_FAILED))
                .none(countByStatus(KnowledgeConstants.EMBEDDING_NONE))
                .autoEnabled(auto != null && auto.isEnabled())
                .autoIntervalSeconds(auto == null || auto.getInterval() == null
                        ? 0 : auto.getInterval().toSeconds())
                .lastAutoRunAt(last == null ? null : last.at())
                .lastAutoScanned(last == null ? null : last.scanned())
                .lastAutoEmbedded(last == null ? null : last.embedded())
                .lastAutoFailed(last == null ? null : last.failed())
                .lastAutoMessage(last == null ? null : last.message())
                .build();
    }

    @Override
    public EmbeddingProbeVO probe() {
        KnowledgeProperties.Embedding config = properties.getEmbedding();
        if (!embeddingClient.isConfigured()) {
            return EmbeddingProbeVO.builder()
                    .enabled(config.isEnabled())
                    .configured(false)
                    .available(false)
                    .model(config.getModel())
                    .latencyMs(0)
                    .message(config.isEnabled() ? "未配置 base-url" : "embedding 未启用")
                    .build();
        }

        EmbeddingClient.EmbeddingCallResult result = embeddingClient.embed(PROBE_TEXT);
        String message = result.message();
        if (result.success() && result.dimension() != config.getDimension()) {
            message = "维度与配置不一致：期望 " + config.getDimension()
                    + "，实际 " + result.dimension();
        }
        return EmbeddingProbeVO.builder()
                .enabled(true)
                .configured(true)
                .available(result.success())
                .model(config.getModel())
                .dimension(result.success() ? result.dimension() : null)
                .latencyMs(result.latencyMs())
                .message(message)
                .build();
    }

    @Override
    public EmbeddingRebuildResultVO rebuild(EmbeddingRebuildDTO request, Long userId, String username) {
        EmbeddingRebuildDTO dto = request == null ? new EmbeddingRebuildDTO() : request;
        KnowledgeProperties.Embedding config = properties.getEmbedding();
        if (!embeddingClient.isConfigured()) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR,
                    "embedding 未启用或未配置 base-url");
        }
        if (!qdrantClient.isConfigured()) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR,
                    "Qdrant 未启用或未配置 url");
        }

        int maxPerRun = Math.max(config.getMaxChunksPerRun(), 1);
        boolean force = Boolean.TRUE.equals(dto.getForce());
        List<EmbedCandidate> candidates = chunkMapper.selectEmbedCandidates(
                dto.getDocumentId(), dto.getVersion(), dto.getModuleId(),
                force, config.getModel(), config.getDimension(), maxPerRun + 1);
        if (candidates.size() > maxPerRun) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "单次最多处理 " + maxPerRun + " 个切块，请按 documentId 分批重建");
        }

        Long jobId = jobService.begin(KnowledgeConstants.JOB_EMBED, dto.getDocumentId(),
                userId, username, dto.getModuleId(), null);
        return embed(candidates, jobId);
    }

    @Override
    public EmbeddingRebuildResultVO autoRun() {
        KnowledgeProperties.Embedding config = properties.getEmbedding();
        KnowledgeProperties.Embedding.Auto auto = config.getAuto();
        if (auto == null || !auto.isEnabled()) {
            return null;
        }
        if (!embeddingClient.isConfigured() || !qdrantClient.isConfigured()) {
            log.debug("embedding 自动任务跳过：embedding 或 Qdrant 未配置");
            return null;
        }

        int maxPerRun = Math.max(auto.getMaxChunksPerRun(), 1);
        List<EmbedCandidate> candidates = chunkMapper.selectEmbedCandidates(
                null, null, null, false, config.getModel(), config.getDimension(), maxPerRun);
        if (candidates.isEmpty()) {
            return null;
        }

        Long jobId = jobService.begin(KnowledgeConstants.JOB_EMBED, null,
                null, AUTO_USERNAME, null, null);
        EmbeddingRebuildResultVO result;
        try {
            result = embed(candidates, jobId);
        } catch (RuntimeException e) {
            lastAutoRun = new AutoRunSnapshot(LocalDateTime.now(), candidates.size(), 0,
                    candidates.size(), truncate(errorMessage(e)));
            throw e;
        }
        lastAutoRun = new AutoRunSnapshot(LocalDateTime.now(),
                nvl(result.getScanned()), nvl(result.getEmbedded()),
                nvl(result.getFailed()), result.getMessage());
        return result;
    }

    /** 同步执行一批已选好的切块；重建与定时任务共用 */
    private EmbeddingRebuildResultVO embed(List<EmbedCandidate> candidates, Long jobId) {
        KnowledgeProperties.Embedding config = properties.getEmbedding();
        long started = System.currentTimeMillis();
        if (candidates.isEmpty()) {
            jobService.succeed(jobId, KnowledgeConstants.STAGE_EMBEDDED, 0);
            return result(jobId, 0, 0, 0, null, 0, "没有待向量化的切块");
        }

        int batchSize = Math.max(config.getBatchSize(), 1);
        int embedded = 0;
        int failed = 0;
        int dimension = 0;
        String firstError = null;
        boolean collectionReady = false;
        boolean collectionBroken = false;

        try {
            for (int from = 0; from < candidates.size(); from += batchSize) {
                List<EmbedCandidate> batch = candidates.subList(
                        from, Math.min(from + batchSize, candidates.size()));
                List<Long> ids = batch.stream().map(EmbedCandidate::getChunkId).toList();
                if (collectionBroken) {
                    markFailed(ids);
                    failed += batch.size();
                    continue;
                }

                markPending(ids);
                EmbeddingClient.EmbeddingBatchResult result = embeddingClient.embedBatch(
                        batch.stream().map(this::embeddingText).toList());
                if (!result.success()) {
                    markFailed(ids);
                    failed += batch.size();
                    firstError = firstError == null ? result.message() : firstError;
                    continue;
                }

                if (!collectionReady) {
                    if (!qdrantClient.ensureCollection(result.dimension())) {
                        markFailed(ids);
                        failed += batch.size();
                        collectionBroken = true;
                        firstError = firstError == null
                                ? "Qdrant collection 不可用或维度不一致" : firstError;
                        continue;
                    }
                    collectionReady = true;
                    dimension = result.dimension();
                }
                if (result.dimension() != dimension) {
                    markFailed(ids);
                    failed += batch.size();
                    firstError = firstError == null ? "同一次重建的向量维度不一致" : firstError;
                    continue;
                }

                List<QdrantClient.QdrantPoint> points = new ArrayList<>(batch.size());
                for (int i = 0; i < batch.size(); i++) {
                    EmbedCandidate candidate = batch.get(i);
                    points.add(new QdrantClient.QdrantPoint(candidate.getChunkId(),
                            result.vectors().get(i), payload(candidate)));
                }
                if (!qdrantClient.upsert(points)) {
                    markFailed(ids);
                    failed += batch.size();
                    firstError = firstError == null ? "写入 Qdrant 失败" : firstError;
                    continue;
                }
                markEmbedded(ids, config.getModel(), dimension);
                embedded += batch.size();
            }
        } catch (RuntimeException e) {
            jobService.fail(jobId, "EMBED_FAILED", errorMessage(e),
                    System.currentTimeMillis() - started);
            throw e;
        }

        long latency = System.currentTimeMillis() - started;
        String message = null;
        if (failed > 0) {
            message = "部分切块向量化失败：" + firstError;
        }
        if (embedded == 0) {
            jobService.fail(jobId, "EMBED_FAILED", truncate(firstError), latency);
        } else {
            jobService.succeed(jobId, KnowledgeConstants.STAGE_EMBEDDED, latency);
        }
        return result(jobId, candidates.size(), embedded, failed,
                dimension == 0 ? null : dimension, latency, message);
    }

    private EmbeddingRebuildResultVO result(Long jobId, int scanned, int embedded, int failed,
                                            Integer dimension, long latencyMs, String message) {
        return EmbeddingRebuildResultVO.builder()
                .jobId(jobId)
                .scanned(scanned)
                .embedded(embedded)
                .failed(failed)
                .dimension(dimension)
                .latencyMs(latencyMs)
                .message(message)
                .build();
    }

    /** 文档标题 > 章节路径 \n\n 正文；正文保持原文，避免引用失真 */
    private String embeddingText(EmbedCandidate candidate) {
        StringBuilder builder = new StringBuilder();
        if (candidate.getDocumentTitle() != null && !candidate.getDocumentTitle().isBlank()) {
            builder.append(candidate.getDocumentTitle().trim());
        }
        if (candidate.getHeadingPath() != null && !candidate.getHeadingPath().isBlank()) {
            if (builder.length() > 0) {
                builder.append(" > ");
            }
            builder.append(candidate.getHeadingPath().trim());
        }
        if (builder.length() > 0) {
            builder.append("\n\n");
        }
        if (candidate.getText() != null) {
            builder.append(candidate.getText());
        }
        return builder.toString();
    }

    private Map<String, Object> payload(EmbedCandidate candidate) {
        Map<String, Object> payload = new LinkedHashMap<>();
        put(payload, "chunkId", candidate.getChunkId());
        put(payload, "documentId", candidate.getDocumentId());
        put(payload, "version", candidate.getVersion());
        put(payload, "moduleId", candidate.getModuleId());
        put(payload, "docType", candidate.getDocType());
        put(payload, "sensitivity", candidate.getSensitivity());
        put(payload, "docStatus", candidate.getDocStatus());
        put(payload, "chunkType", candidate.getChunkType());
        put(payload, "metricCodes", candidate.getMetricCodes());
        put(payload, "tags", candidate.getTags());
        put(payload, "contentHash", candidate.getContentHash());
        return payload;
    }

    private void put(Map<String, Object> payload, String key, Object value) {
        if (value != null) {
            payload.put(key, value);
        }
    }

    private void markPending(List<Long> ids) {
        updateStatus(ids, KnowledgeConstants.EMBEDDING_PENDING);
    }

    private void markFailed(List<Long> ids) {
        updateStatus(ids, KnowledgeConstants.EMBEDDING_FAILED);
    }

    private void updateStatus(List<Long> ids, String status) {
        if (ids.isEmpty()) {
            return;
        }
        chunkMapper.update(null, new LambdaUpdateWrapper<RqChunk>()
                .in(RqChunk::getId, ids)
                .set(RqChunk::getEmbeddingStatus, status));
    }

    private void markEmbedded(List<Long> ids, String model, int dimension) {
        if (ids.isEmpty()) {
            return;
        }
        chunkMapper.update(null, new LambdaUpdateWrapper<RqChunk>()
                .in(RqChunk::getId, ids)
                .set(RqChunk::getEmbeddingStatus, KnowledgeConstants.EMBEDDING_EMBEDDED)
                .set(RqChunk::getEmbeddingModel, model)
                .set(RqChunk::getEmbeddingDim, dimension)
                .setSql("vector_id = id"));
    }

    private long countByStatus(String status) {
        return chunkMapper.selectCount(
                new LambdaQueryWrapper<RqChunk>().eq(RqChunk::getEmbeddingStatus, status));
    }

    private String errorMessage(Throwable e) {
        String message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }

    private String truncate(String message) {
        if (message == null) {
            return "embedding 失败";
        }
        return message.length() <= MAX_ERROR_CHARS
                ? message
                : message.substring(0, MAX_ERROR_CHARS) + "…";
    }

    private int nvl(Integer value) {
        return value == null ? 0 : value;
    }

    private record AutoRunSnapshot(LocalDateTime at, int scanned, int embedded,
                                   int failed, String message) {
    }
}
