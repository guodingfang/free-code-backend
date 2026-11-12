package com.free.knowledge.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.knowledge.client.embedding.EmbeddingClient;
import com.free.knowledge.client.qdrant.QdrantClient;
import com.free.knowledge.config.KnowledgeProperties;
import com.free.knowledge.mapper.RqChunkMapper;
import com.free.knowledge.mapper.RqDocPageLinkMapper;
import com.free.knowledge.mapper.RqDocumentMapper;
import com.free.knowledge.model.dto.KnowledgeRetrieveDTO;
import com.free.knowledge.model.dto.KnowledgeSearchDTO;
import com.free.knowledge.model.dto.KnowledgeSearchFilterDTO;
import com.free.knowledge.model.entity.RqChunk;
import com.free.knowledge.model.entity.RqDocPageLink;
import com.free.knowledge.model.entity.RqDocument;
import com.free.knowledge.model.projection.ChunkSearchHit;
import com.free.knowledge.model.vo.CitationVO;
import com.free.knowledge.model.vo.KnowledgeRetrieveVO;
import com.free.knowledge.model.vo.RetrieveChunkVO;
import com.free.knowledge.model.vo.SearchHitVO;
import com.free.knowledge.model.vo.SearchResultVO;
import com.free.knowledge.service.SearchService;
import com.free.knowledge.service.DocumentAclService;
import com.free.knowledge.service.support.KnowledgeConstants;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class SearchServiceImpl implements SearchService {

    private static final String MODE_KEYWORD = "keyword";
    private static final String MODE_HYBRID = "hybrid";
    private static final int DEFAULT_PAGE_SIZE = 12;
    private static final int MAX_PAGE_SIZE = 50;
    private static final int MAX_QUERY_CHARS = 200;
    private static final int SNIPPET_CHARS = 300;
    private static final int MAX_METRIC_CODES = 20;
    private static final int MAX_TAGS = 10;
    private static final int MAX_TAG_CHARS = 50;
    private static final int MAX_HIGHLIGHTS = 10;
    /** 混合检索两路各取多少候选 */
    private static final int HYBRID_CANDIDATES = 50;
    /** RRF 常数；论文默认 60 */
    private static final int RRF_K = 60;
    private static final int MAX_HYBRID_CANDIDATES = HYBRID_CANDIDATES * 2;
    private static final int DEFAULT_RETRIEVE_TOP_K = 8;
    private static final int MAX_RETRIEVE_TOP_K = 20;
    private static final int DEFAULT_MAX_CHARS_PER_CHUNK = 1200;
    private static final int MAX_CHARS_PER_CHUNK = 4000;
    private static final Pattern METRIC_CODE_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{1,32}$");

    /** 未指定密级时默认允许的密级；confidential 不进默认检索结果 */
    private static final List<String> DEFAULT_SENSITIVITIES =
            List.of("public", KnowledgeConstants.SENSITIVITY_INTERNAL);
    private static final List<String> DEFAULT_STATUSES = List.of(KnowledgeConstants.STATUS_ACTIVE);

    private final RqChunkMapper chunkMapper;
    private final RqDocumentMapper documentMapper;
    private final RqDocPageLinkMapper pageLinkMapper;
    private final EmbeddingClient embeddingClient;
    private final QdrantClient qdrantClient;
    private final KnowledgeProperties properties;
    private final DocumentAclService documentAclService;

    @Override
    public SearchResultVO search(KnowledgeSearchDTO dto) {
        String query = dto.getQuery() == null ? "" : dto.getQuery().trim();
        if (query.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "query 不能为空");
        }
        if (query.length() > MAX_QUERY_CHARS) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "query 不能超过 " + MAX_QUERY_CHARS + " 字符");
        }
        String mode = dto.getMode() == null || dto.getMode().isBlank()
                ? MODE_KEYWORD
                : dto.getMode().trim().toLowerCase(Locale.ROOT);
        if (!MODE_KEYWORD.equals(mode) && !MODE_HYBRID.equals(mode)) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "仅支持 keyword / hybrid 检索，mode=" + dto.getMode());
        }

        KnowledgeSearchFilterDTO request = dto.getFilters() == null
                ? new KnowledgeSearchFilterDTO()
                : dto.getFilters();
        Filters filters = normalizeFilters(request);
        int pageNo = dto.getPage() != null && dto.getPage() > 0 ? dto.getPage() : 1;
        int pageSize = resolvePageSize(dto);
        int offset = (pageNo - 1) * pageSize;

        if (MODE_HYBRID.equals(mode)) {
            SearchResultVO hybrid = hybridSearch(query, filters, pageSize, offset);
            if (hybrid != null) {
                return hybrid;
            }
            // embedding / Qdrant 不可用：退回 keyword，并明确告知前端本次没有用向量
            SearchResultVO fallback = keywordSearch(query, filters, pageSize, offset);
            fallback.setFallback(true);
            return fallback;
        }
        return keywordSearch(query, filters, pageSize, offset);
    }

    @Override
    public KnowledgeRetrieveVO retrieve(KnowledgeRetrieveDTO dto) {
        if (dto == null || dto.getQuery() == null || dto.getQuery().isBlank()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "query 不能为空");
        }
        int topK = clamp(dto.getTopK(), 1, MAX_RETRIEVE_TOP_K, DEFAULT_RETRIEVE_TOP_K);
        int maxChars = clamp(dto.getMaxCharsPerChunk(), 1, MAX_CHARS_PER_CHUNK,
                DEFAULT_MAX_CHARS_PER_CHUNK);

        KnowledgeSearchDTO searchDTO = new KnowledgeSearchDTO();
        searchDTO.setQuery(dto.getQuery());
        searchDTO.setFilters(dto.getFilters());
        searchDTO.setMode(dto.getMode() == null || dto.getMode().isBlank()
                ? MODE_HYBRID : dto.getMode());
        searchDTO.setPageSize(topK);
        SearchResultVO result = search(searchDTO);

        List<Long> chunkIds = result.getList().stream()
                .map(SearchHitVO::getChunkId)
                .filter(Objects::nonNull)
                .toList();
        Map<Long, RqChunk> chunkMap = loadChunks(chunkIds);
        List<RetrieveChunkVO> chunks = new ArrayList<>(result.getList().size());
        for (SearchHitVO hit : result.getList()) {
            RqChunk chunk = chunkMap.get(hit.getChunkId());
            if (chunk == null) {
                continue;
            }
            chunks.add(RetrieveChunkVO.builder()
                    .chunkId(chunk.getId())
                    .documentId(hit.getDocumentId())
                    .documentTitle(hit.getDocumentTitle())
                    .version(hit.getVersion())
                    .headingPath(hit.getHeadingPath())
                    .chunkType(hit.getChunkType())
                    .text(truncateText(chunk.getText(), maxChars))
                    .snippet(hit.getSnippet())
                    .score(hit.getScore())
                    .sensitivity(hit.getSensitivity())
                    .build());
        }
        return KnowledgeRetrieveVO.builder()
                .mode(result.getMode())
                .vectorUsed(result.getVectorUsed())
                .fallback(result.getFallback())
                .chunks(chunks)
                .citations(result.getCitations())
                .build();
    }

    private int clamp(Integer value, int min, int max, int defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        return Math.min(Math.max(value, min), max);
    }

    private String truncateText(String text, int maxChars) {
        if (text == null || text.length() <= maxChars) {
            return text;
        }
        return text.substring(0, maxChars) + "…";
    }

    // ------------------------------------------------------------------
    // keyword
    // ------------------------------------------------------------------

    private SearchResultVO keywordSearch(String query, Filters filters, int pageSize, int offset) {
        long total = chunkMapper.countSearch(query, filters.moduleId(),
                filters.pageId(), filters.metricCodeLiterals(), filters.sensitivities(),
                filters.statuses(), filters.chunkTypes(), filters.docType(), filters.tags(),
                filters.ownerId());
        List<ChunkSearchHit> hits = total == 0
                ? List.of()
                : chunkMapper.search(query, filters.moduleId(),
                        filters.pageId(), filters.metricCodeLiterals(), filters.sensitivities(),
                        filters.statuses(), filters.chunkTypes(), filters.docType(), filters.tags(),
                        filters.ownerId(), offset, pageSize);

        SearchResultVO result = baseResult(query, MODE_KEYWORD, (int) Math.min(total, Integer.MAX_VALUE));
        result.setVectorUsed(false);
        result.setFallback(total == 0);
        if (hits.isEmpty()) {
            return result;
        }

        Map<Long, RqChunk> chunkMap = loadChunks(
                hits.stream().map(ChunkSearchHit::getChunkId).toList());
        Map<Long, RqDocument> documentMap = loadDocuments(chunkMap.values().stream()
                .map(RqChunk::getDocumentId).toList());
        Set<String> statusSet = Set.copyOf(filters.statuses());
        for (ChunkSearchHit hit : hits) {
            RqChunk chunk = chunkMap.get(hit.getChunkId());
            if (chunk == null) {
                continue;
            }
            RqDocument document = documentMap.get(chunk.getDocumentId());
            if (document == null
                    || !Objects.equals(chunk.getVersion(), document.getCurrentVersion())
                    || !statusSet.contains(document.getStatus())
                    || !documentAclService.canRead(document)) {
                // 检索与回表之间文档被删除 / 发布新版本 / 权限变化时直接丢弃
                continue;
            }
            result.getList().add(toSearchHit(chunk, document, hit.getScore(), query));
            result.getCitations().add(toCitation(chunk, document, hit.getScore()));
        }
        return result;
    }

    // ------------------------------------------------------------------
    // hybrid
    // ------------------------------------------------------------------

    /**
     * 关键词 + 向量 RRF 融合。
     *
     * @return null 表示向量链路不可用，调用方应退回 keyword
     */
    private SearchResultVO hybridSearch(String query, Filters filters, int pageSize, int offset) {
        if (!embeddingClient.isConfigured() || !qdrantClient.isConfigured()) {
            log.debug("hybrid 降级 keyword：embedding 或 Qdrant 未配置");
            return null;
        }

        List<ChunkSearchHit> keywordHits = chunkMapper.search(query, filters.moduleId(),
                filters.pageId(), filters.metricCodeLiterals(), filters.sensitivities(),
                filters.statuses(), filters.chunkTypes(), filters.docType(), filters.tags(),
                filters.ownerId(), 0, HYBRID_CANDIDATES);

        EmbeddingClient.EmbeddingCallResult embedding = embeddingClient.embed(query);
        if (!embedding.success()) {
            log.warn("hybrid 降级 keyword：embedding 失败, reason={}", embedding.message());
            return null;
        }

        int vectorLimit = properties.getQdrant().getTopK() > 0
                ? Math.min(properties.getQdrant().getTopK(), MAX_HYBRID_CANDIDATES)
                : HYBRID_CANDIDATES;
        QdrantClient.QdrantSearchResult vectorResult = qdrantClient.search(
                embedding.vector(), buildQdrantFilter(filters), vectorLimit);
        if (!vectorResult.success()) {
            log.warn("hybrid 降级 keyword：Qdrant 检索失败");
            return null;
        }

        Map<Long, Double> fused = fuse(keywordHits, vectorResult.hits());
        List<Long> orderedIds = fused.entrySet().stream()
                .sorted(Map.Entry.<Long, Double>comparingByValue().reversed())
                .limit(MAX_HYBRID_CANDIDATES)
                .map(Map.Entry::getKey)
                .toList();
        if (orderedIds.isEmpty()) {
            SearchResultVO empty = baseResult(query, MODE_HYBRID, 0);
            empty.setVectorUsed(true);
            empty.setFallback(true);
            return empty;
        }

        Map<Long, RqChunk> chunkMap = loadChunks(orderedIds);
        Map<Long, RqDocument> documentMap = loadDocuments(chunkMap.values().stream()
                .map(RqChunk::getDocumentId).toList());
        Set<Long> pageDocumentIds = filters.pageId() == null
                ? Set.of()
                : loadPageDocumentIds(documentMap.keySet(), filters.pageId());

        List<Matched> matched = new ArrayList<>();
        for (Long id : orderedIds) {
            RqChunk chunk = chunkMap.get(id);
            RqDocument document = chunk == null ? null : documentMap.get(chunk.getDocumentId());
            if (matches(chunk, document, filters, pageDocumentIds)) {
                matched.add(new Matched(chunk, document, fused.getOrDefault(id, 0D)));
            }
        }

        // hybrid 的 total 是融合后、回表复核通过的候选数（≤100），不是全量命中数
        SearchResultVO result = baseResult(query, MODE_HYBRID, matched.size());
        result.setVectorUsed(true);
        result.setFallback(matched.isEmpty());
        int from = Math.min(offset, matched.size());
        int to = Math.min(from + pageSize, matched.size());
        for (Matched item : matched.subList(from, to)) {
            result.getList().add(toSearchHit(item.chunk(), item.document(), item.score(), query));
            result.getCitations().add(toCitation(item.chunk(), item.document(), item.score()));
        }
        return result;
    }

    /** RRF：score = Σ 1 / (k + rank)，两路按 rank 从 1 开始 */
    private Map<Long, Double> fuse(List<ChunkSearchHit> keywordHits,
                                   List<QdrantClient.QdrantHit> vectorHits) {
        Map<Long, Double> scores = new LinkedHashMap<>();
        int rank = 1;
        for (ChunkSearchHit hit : keywordHits) {
            if (hit.getChunkId() != null) {
                scores.merge(hit.getChunkId(), 1D / (RRF_K + rank), Double::sum);
            }
            rank++;
        }
        rank = 1;
        for (QdrantClient.QdrantHit hit : vectorHits) {
            scores.merge(hit.id(), 1D / (RRF_K + rank), Double::sum);
            rank++;
        }
        return scores;
    }

    /**
     * payload 预过滤。pageId 没有 payload 依据（{@code rq_chunk.page_ids} 从不写入），
     * 只能在回表后用 rq_doc_page_link 复核，会降低该条件下的召回。
     */
    private QdrantClient.QdrantFilter buildQdrantFilter(Filters filters) {
        return new QdrantClient.QdrantFilter()
                .match("moduleId", filters.moduleId())
                .match("docType", filters.docType())
                .matchAny("tags", filters.tags())
                .matchAny("sensitivity", filters.sensitivities())
                .matchAny("docStatus", filters.statuses())
                .matchAny("chunkType", filters.chunkTypes())
                .matchAny("metricCodes", filters.metricCodes());
    }

    /**
     * 回表复核：payload 是 embedding 时的快照，文档改状态/密级/归属后可能过期，
     * 以 MySQL 当前值为准，与 keyword 的 SQL 过滤语义保持一致。
     */
    private boolean matches(RqChunk chunk, RqDocument document, Filters filters,
                            Set<Long> pageDocumentIds) {
        if (chunk == null || document == null) {
            return false;
        }
        if (!Objects.equals(chunk.getVersion(), document.getCurrentVersion())) {
            return false;
        }
        if (!filters.statuses().contains(document.getStatus())
                || !filters.sensitivities().contains(document.getSensitivity())
                || !documentAclService.canRead(document)) {
            return false;
        }
        if (filters.moduleId() != null && !filters.moduleId().equals(document.getModuleId())) {
            return false;
        }
        if (filters.pageId() != null && !pageDocumentIds.contains(document.getId())) {
            return false;
        }
        if (filters.docType() != null && !filters.docType().equals(document.getDocType())) {
            return false;
        }
        if (filters.ownerId() != null && !filters.ownerId().equals(document.getOwnerId())) {
            return false;
        }
        if (!filters.chunkTypes().isEmpty()
                && !filters.chunkTypes().contains(chunk.getChunkType())) {
            return false;
        }
        if (!filters.metricCodes().isEmpty()
                && !intersects(chunk.getMetricCodes(), filters.metricCodes())) {
            return false;
        }
        return filters.tags().isEmpty() || intersects(document.getTags(), filters.tags());
    }

    private boolean intersects(List<String> values, List<String> expected) {
        if (values == null || values.isEmpty()) {
            return false;
        }
        for (String value : values) {
            if (expected.contains(value)) {
                return true;
            }
        }
        return false;
    }

    private Set<Long> loadPageDocumentIds(Set<Long> documentIds, Long pageId) {
        if (documentIds.isEmpty()) {
            return Set.of();
        }
        return pageLinkMapper.selectList(new LambdaQueryWrapper<RqDocPageLink>()
                        .in(RqDocPageLink::getDocumentId, documentIds)
                        .eq(RqDocPageLink::getPageId, pageId))
                .stream()
                .map(RqDocPageLink::getDocumentId)
                .collect(Collectors.toSet());
    }

    // ------------------------------------------------------------------
    // 公共装配
    // ------------------------------------------------------------------

    private Map<Long, RqChunk> loadChunks(List<Long> chunkIds) {
        List<Long> distinct = chunkIds.stream()
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (distinct.isEmpty()) {
            return Map.of();
        }
        return chunkMapper.selectBatchIds(distinct).stream()
                .collect(Collectors.toMap(RqChunk::getId, Function.identity()));
    }

    private Map<Long, RqDocument> loadDocuments(List<Long> documentIds) {
        List<Long> distinct = documentIds.stream()
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (distinct.isEmpty()) {
            return Map.of();
        }
        return documentMapper.selectBatchIds(distinct).stream()
                .collect(Collectors.toMap(RqDocument::getId, Function.identity()));
    }

    private SearchResultVO baseResult(String query, String mode, int total) {
        SearchResultVO result = new SearchResultVO();
        result.setQuery(query);
        result.setMode(mode);
        result.setVectorUsed(false);
        result.setList(new ArrayList<>());
        result.setCitations(new ArrayList<>());
        result.setTotal(total);
        result.setFallback(false);
        return result;
    }

    private SearchHitVO toSearchHit(RqChunk chunk, RqDocument document, Double score, String query) {
        SearchHitVO vo = new SearchHitVO();
        vo.setChunkId(chunk.getId());
        vo.setDocumentId(document.getId());
        vo.setDocumentCode(document.getCode());
        vo.setDocumentTitle(document.getTitle());
        vo.setVersion(chunk.getVersion());
        vo.setChunkNo(chunk.getChunkNo());
        vo.setChunkType(chunk.getChunkType());
        vo.setHeadingPath(chunk.getHeadingPath());
        String snippet = snippet(chunk.getText());
        vo.setSnippet(snippet);
        vo.setHighlights(highlights(snippet, query));
        vo.setTextLen(chunk.getTextLen());
        vo.setMetricCodes(chunk.getMetricCodes() == null ? List.of() : chunk.getMetricCodes());
        vo.setSensitivity(chunk.getSensitivity());
        vo.setScore(score);
        return vo;
    }

    private CitationVO toCitation(RqChunk chunk, RqDocument document, Double score) {
        CitationVO vo = new CitationVO();
        vo.setChunkId(chunk.getId());
        vo.setDocumentId(document.getId());
        vo.setDocumentTitle(document.getTitle());
        vo.setVersion(chunk.getVersion());
        vo.setHeadingPath(chunk.getHeadingPath());
        vo.setSnippet(snippet(chunk.getText()));
        vo.setScore(score);
        return vo;
    }

    private String snippet(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        String oneLine = text.replaceAll("\\s+", " ").trim();
        return oneLine.length() <= SNIPPET_CHARS
                ? oneLine
                : oneLine.substring(0, SNIPPET_CHARS) + "…";
    }

    private int resolvePageSize(KnowledgeSearchDTO dto) {
        Integer requested = dto.getPageSize() != null ? dto.getPageSize() : dto.getTopK();
        if (requested == null) {
            return DEFAULT_PAGE_SIZE;
        }
        return Math.min(Math.max(requested, 1), MAX_PAGE_SIZE);
    }

    // ------------------------------------------------------------------
    // 参数归一化
    // ------------------------------------------------------------------

    private Filters normalizeFilters(KnowledgeSearchFilterDTO request) {
        List<String> sensitivities = normalizeEnums(request.getSensitivity(),
                KnowledgeConstants.SENSITIVITIES, "sensitivity");
        if (sensitivities.isEmpty()) {
            sensitivities = DEFAULT_SENSITIVITIES;
        }
        List<String> statuses = normalizeEnums(request.getStatus(),
                KnowledgeConstants.DOC_STATUSES, "status");
        if (statuses.isEmpty()) {
            statuses = DEFAULT_STATUSES;
        }
        List<String> chunkTypes = normalizeEnums(request.getChunkTypes(),
                KnowledgeConstants.CHUNK_TYPES, "chunkTypes");
        List<String> metricCodes = normalizeMetricCodes(request.getMetricCodes());
        List<String> metricCodeLiterals = metricCodes.stream()
                .map(code -> "\"" + code + "\"")
                .toList();
        String docType = normalizeOptionalEnum(request.getDocType(),
                KnowledgeConstants.DOC_TYPES, "docType");
        List<String> tags = normalizeTags(request.getTags());
        return new Filters(request.getModuleId(), request.getPageId(), request.getOwnerId(),
                sensitivities, statuses, chunkTypes, metricCodes, metricCodeLiterals,
                docType, tags);
    }

    private String normalizeOptionalEnum(String value, Set<String> allowed, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        if (!allowed.contains(normalized)) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    field + " 不支持: " + value + "，可选值 " + allowed);
        }
        return normalized;
    }

    private List<String> normalizeTags(List<String> tags) {
        if (tags == null || tags.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (String raw : tags) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String tag = raw.trim();
            if (tag.length() > MAX_TAG_CHARS) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "单个标签不能超过 " + MAX_TAG_CHARS + " 字符");
            }
            result.add(tag);
        }
        if (result.size() > MAX_TAGS) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "标签数量不能超过 " + MAX_TAGS + " 个");
        }
        return new ArrayList<>(result);
    }

    /**
     * 在纯文本 snippet 中找出查询词。中文整句通常不会连续命中，
     * 因此先按空白/标点切词，再用查询串的 2–4 字子串兜底；只返回词，不返回 HTML。
     */
    private List<String> highlights(String snippet, String query) {
        if (snippet == null || snippet.isEmpty() || query == null || query.isBlank()) {
            return List.of();
        }
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (String token : query.trim().split("[\\s,，、;；。.!！?？]+")) {
            addHighlight(result, snippet, token);
        }
        int maxGram = Math.min(4, query.length());
        for (int len = maxGram; len >= 2 && result.size() < MAX_HIGHLIGHTS; len--) {
            for (int i = 0; i + len <= query.length() && result.size() < MAX_HIGHLIGHTS; i++) {
                addHighlight(result, snippet, query.substring(i, i + len));
            }
        }
        return new ArrayList<>(result);
    }

    private void addHighlight(Set<String> result, String snippet, String term) {
        if (result.size() >= MAX_HIGHLIGHTS) {
            return;
        }
        if (term != null && term.length() >= 2 && snippet.contains(term)) {
            result.add(term);
        }
    }

    /**
     * 校验并小写化枚举过滤值；空列表表示不限制。
     */
    private List<String> normalizeEnums(List<String> values, Set<String> allowed, String field) {
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (String raw : values) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String value = raw.trim().toLowerCase(Locale.ROOT);
            if (!allowed.contains(value)) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        field + " 不支持: " + raw + "，可选值 " + allowed);
            }
            result.add(value);
        }
        return new ArrayList<>(result);
    }

    /**
     * metricCodes 统一转大写；keyword SQL 需要再包成 JSON 字符串字面量（含引号）。
     */
    private List<String> normalizeMetricCodes(List<String> metricCodes) {
        if (metricCodes == null || metricCodes.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (String raw : metricCodes) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String code = raw.trim().toUpperCase(Locale.ROOT);
            if (!METRIC_CODE_PATTERN.matcher(code).matches()) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "metricCode 非法: " + raw);
            }
            result.add(code);
            if (result.size() >= MAX_METRIC_CODES) {
                break;
            }
        }
        return new ArrayList<>(result);
    }

    /** 归一化后的检索条件，避免 keyword / hybrid 两路语义漂移 */
    private record Filters(Long moduleId, Long pageId, Long ownerId,
                           List<String> sensitivities, List<String> statuses,
                           List<String> chunkTypes, List<String> metricCodes,
                           List<String> metricCodeLiterals, String docType,
                           List<String> tags) {
    }

    private record Matched(RqChunk chunk, RqDocument document, Double score) {
    }
}
