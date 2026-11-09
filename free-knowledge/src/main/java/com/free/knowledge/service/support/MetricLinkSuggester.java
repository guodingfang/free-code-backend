package com.free.knowledge.service.support;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.free.knowledge.mapper.RqChunkMapper;
import com.free.knowledge.mapper.RqDocMetricLinkMapper;
import com.free.knowledge.mapper.RqMetricMapper;
import com.free.knowledge.model.entity.RqChunk;
import com.free.knowledge.model.entity.RqDocMetricLink;
import com.free.knowledge.model.entity.RqMetric;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 文档导入后的指标自动发现（规则版）。
 * <p>
 * 只做「已有指标」的匹配，不凭空创建指标：
 * <ul>
 *   <li>指标 code 在切块正文中整词出现 → 置信度 0.90；</li>
 *   <li>指标 name（≥2 字）出现在正文中 → 置信度 0.80；</li>
 *   <li>切块类型是 metric_def 时关系记为 defines，否则 uses；</li>
 *   <li>命中结果写成 source=auto / status=suggested，等人工 confirm / reject。</li>
 * </ul>
 * 明确不覆盖人工关联（source=manual）与已被用户忽略（rejected）的记录。
 * 整个流程由调用方 fail-open 包裹，失败不影响文档入库。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MetricLinkSuggester {

    /** 单篇文档参与匹配的切块上限，超出部分跳过（避免导入变慢） */
    private static final int MAX_CHUNKS = 300;
    /** 参与匹配的指标上限（active，按更新时间倒序） */
    private static final int MAX_METRICS = 300;
    /** 单篇文档最多产出多少条建议 */
    private static final int MAX_SUGGESTIONS = 50;
    private static final int MIN_NAME_LENGTH = 2;
    private static final Pattern CODE_TOKEN =
            Pattern.compile("[A-Za-z][A-Za-z0-9_]{2,31}");

    private static final BigDecimal CODE_CONFIDENCE = new BigDecimal("0.9000");
    private static final BigDecimal NAME_CONFIDENCE = new BigDecimal("0.8000");

    private final RqChunkMapper chunkMapper;
    private final RqMetricMapper metricMapper;
    private final RqDocMetricLinkMapper metricLinkMapper;

    /**
     * 为指定文档版本生成指标关联建议。
     *
     * @return 新建 / 更新 / 跳过的条数，便于日志与后续评估
     */
    public SuggestionResult suggest(Long documentId, Integer version) {
        if (documentId == null || version == null || version <= 0) {
            return new SuggestionResult(0, 0, 0);
        }
        List<RqChunk> chunks = chunkMapper.selectList(new LambdaQueryWrapper<RqChunk>()
                .eq(RqChunk::getDocumentId, documentId)
                .eq(RqChunk::getVersion, version)
                .orderByAsc(RqChunk::getChunkNo)
                .last("LIMIT " + MAX_CHUNKS));
        if (chunks.isEmpty()) {
            return new SuggestionResult(0, 0, 0);
        }
        List<RqMetric> metrics = metricMapper.selectList(new LambdaQueryWrapper<RqMetric>()
                .eq(RqMetric::getStatus, KnowledgeConstants.METRIC_ACTIVE)
                .orderByDesc(RqMetric::getUpdatedAt)
                .last("LIMIT " + MAX_METRICS));
        if (metrics.isEmpty()) {
            return new SuggestionResult(0, 0, 0);
        }

        Map<String, RqMetric> byCode = new HashMap<>();
        List<MetricText> byName = new ArrayList<>();
        for (RqMetric metric : metrics) {
            if (StringUtils.hasText(metric.getCode())) {
                byCode.putIfAbsent(metric.getCode().trim().toUpperCase(Locale.ROOT), metric);
            }
            String name = metric.getName() == null ? "" : metric.getName().trim();
            if (name.length() >= MIN_NAME_LENGTH) {
                byName.add(new MetricText(metric, name.toLowerCase(Locale.ROOT)));
            }
        }

        Map<CandidateKey, Candidate> best = new LinkedHashMap<>();
        for (RqChunk chunk : chunks) {
            String text = chunk.getText();
            if (!StringUtils.hasText(text)) {
                continue;
            }
            Set<Long> matched = new LinkedHashSet<>();
            for (String token : codeTokens(text)) {
                RqMetric metric = byCode.get(token);
                if (metric != null && matched.add(metric.getId())) {
                    record(best, chunk, metric, CODE_CONFIDENCE);
                }
            }
            String lower = text.toLowerCase(Locale.ROOT);
            for (MetricText metricText : byName) {
                if (matched.contains(metricText.metric().getId())) {
                    continue;
                }
                if (lower.contains(metricText.nameLower())) {
                    matched.add(metricText.metric().getId());
                    record(best, chunk, metricText.metric(), NAME_CONFIDENCE);
                }
            }
        }
        if (best.isEmpty()) {
            return new SuggestionResult(0, 0, 0);
        }

        List<Candidate> candidates = new ArrayList<>(best.values());
        candidates.sort(Comparator.comparing(Candidate::confidence).reversed());
        if (candidates.size() > MAX_SUGGESTIONS) {
            candidates = candidates.subList(0, MAX_SUGGESTIONS);
        }

        int created = 0;
        int updated = 0;
        int skipped = 0;
        for (Candidate candidate : candidates) {
            RqDocMetricLink existing = findLink(documentId, candidate.metric().getId(),
                    candidate.relationType());
            if (existing == null) {
                metricLinkMapper.insert(newLink(documentId, version, candidate));
                created++;
                continue;
            }
            if (isUserOwned(existing)) {
                // 人工确认过或明确忽略过的记录，不被自动发现改写
                skipped++;
                continue;
            }
            existing.setConfidence(candidate.confidence());
            existing.setEvidenceChunkId(candidate.chunk().getId());
            existing.setDocVersion(version);
            metricLinkMapper.updateById(existing);
            updated++;
        }
        log.info("指标自动发现完成: documentId={}, version={}, created={}, updated={}, skipped={}",
                documentId, version, created, updated, skipped);
        return new SuggestionResult(created, updated, skipped);
    }

    private void record(Map<CandidateKey, Candidate> best, RqChunk chunk, RqMetric metric,
                        BigDecimal confidence) {
        String relationType = KnowledgeConstants.CHUNK_METRIC_DEF.equals(chunk.getChunkType())
                ? KnowledgeConstants.METRIC_RELATION_DEFINES
                : "uses";
        CandidateKey key = new CandidateKey(metric.getId(), relationType);
        Candidate current = best.get(key);
        if (current == null || confidence.compareTo(current.confidence()) > 0) {
            best.put(key, new Candidate(metric, chunk, relationType, confidence));
        }
    }

    private List<String> codeTokens(String text) {
        List<String> tokens = new ArrayList<>();
        Matcher matcher = CODE_TOKEN.matcher(text);
        while (matcher.find()) {
            tokens.add(matcher.group().toUpperCase(Locale.ROOT));
        }
        return tokens;
    }

    private RqDocMetricLink newLink(Long documentId, Integer version, Candidate candidate) {
        RqDocMetricLink link = new RqDocMetricLink();
        link.setDocumentId(documentId);
        link.setDocVersion(version);
        link.setMetricId(candidate.metric().getId());
        link.setRelationType(candidate.relationType());
        link.setEvidenceChunkId(candidate.chunk().getId());
        link.setConfidence(candidate.confidence());
        link.setSource(KnowledgeConstants.LINK_SOURCE_AUTO);
        link.setStatus(KnowledgeConstants.LINK_STATUS_SUGGESTED);
        return link;
    }

    private RqDocMetricLink findLink(Long documentId, Long metricId, String relationType) {
        return metricLinkMapper.selectOne(new LambdaQueryWrapper<RqDocMetricLink>()
                .eq(RqDocMetricLink::getDocumentId, documentId)
                .eq(RqDocMetricLink::getMetricId, metricId)
                .eq(RqDocMetricLink::getRelationType, relationType));
    }

    private boolean isUserOwned(RqDocMetricLink link) {
        return KnowledgeConstants.LINK_SOURCE_MANUAL.equals(link.getSource())
                || KnowledgeConstants.LINK_STATUS_CONFIRMED.equals(link.getStatus())
                || KnowledgeConstants.LINK_STATUS_REJECTED.equals(link.getStatus());
    }

    public record SuggestionResult(int created, int updated, int skipped) {
    }

    private record CandidateKey(Long metricId, String relationType) {
    }

    private record Candidate(RqMetric metric, RqChunk chunk, String relationType,
                             BigDecimal confidence) {
    }

    private record MetricText(RqMetric metric, String nameLower) {
    }
}
