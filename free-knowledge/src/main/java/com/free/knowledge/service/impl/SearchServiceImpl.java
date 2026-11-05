package com.free.knowledge.service.impl;

import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.knowledge.mapper.RqChunkMapper;
import com.free.knowledge.mapper.RqDocumentMapper;
import com.free.knowledge.model.dto.KnowledgeSearchDTO;
import com.free.knowledge.model.dto.KnowledgeSearchFilterDTO;
import com.free.knowledge.model.entity.RqChunk;
import com.free.knowledge.model.entity.RqDocument;
import com.free.knowledge.model.projection.ChunkSearchHit;
import com.free.knowledge.model.vo.CitationVO;
import com.free.knowledge.model.vo.SearchHitVO;
import com.free.knowledge.model.vo.SearchResultVO;
import com.free.knowledge.service.SearchService;
import com.free.knowledge.service.support.KnowledgeConstants;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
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
    private static final int DEFAULT_PAGE_SIZE = 12;
    private static final int MAX_PAGE_SIZE = 50;
    private static final int MAX_QUERY_CHARS = 200;
    private static final int SNIPPET_CHARS = 300;
    private static final int MAX_METRIC_CODES = 20;
    private static final int MAX_TAGS = 10;
    private static final int MAX_TAG_CHARS = 50;
    private static final int MAX_HIGHLIGHTS = 10;
    private static final Pattern METRIC_CODE_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{1,32}$");

    /** 未指定密级时默认允许的密级；confidential 不进默认检索结果 */
    private static final List<String> DEFAULT_SENSITIVITIES =
            List.of("public", KnowledgeConstants.SENSITIVITY_INTERNAL);
    private static final List<String> DEFAULT_STATUSES = List.of(KnowledgeConstants.STATUS_ACTIVE);

    private final RqChunkMapper chunkMapper;
    private final RqDocumentMapper documentMapper;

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
        if (!MODE_KEYWORD.equals(mode)) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "当前仅支持 keyword 检索，mode=" + dto.getMode());
        }

        KnowledgeSearchFilterDTO filters = dto.getFilters() == null
                ? new KnowledgeSearchFilterDTO()
                : dto.getFilters();
        List<String> sensitivities = normalizeEnums(filters.getSensitivity(),
                KnowledgeConstants.SENSITIVITIES, "sensitivity");
        if (sensitivities.isEmpty()) {
            sensitivities = DEFAULT_SENSITIVITIES;
        }
        List<String> statuses = normalizeEnums(filters.getStatus(),
                KnowledgeConstants.DOC_STATUSES, "status");
        if (statuses.isEmpty()) {
            statuses = DEFAULT_STATUSES;
        }
        List<String> chunkTypes = normalizeEnums(filters.getChunkTypes(),
                KnowledgeConstants.CHUNK_TYPES, "chunkTypes");
        List<String> metricCodes = normalizeMetricCodes(filters.getMetricCodes());
        String docType = normalizeOptionalEnum(filters.getDocType(),
                KnowledgeConstants.DOC_TYPES, "docType");
        List<String> tags = normalizeTags(filters.getTags());
        int pageNo = dto.getPage() != null && dto.getPage() > 0 ? dto.getPage() : 1;
        int pageSize = resolvePageSize(dto);
        int offset = (pageNo - 1) * pageSize;

        long total = chunkMapper.countSearch(query, filters.getModuleId(),
                filters.getPageId(), metricCodes, sensitivities, statuses, chunkTypes,
                docType, tags, filters.getOwnerId());
        List<ChunkSearchHit> hits = total == 0
                ? List.of()
                : chunkMapper.search(query, filters.getModuleId(),
                        filters.getPageId(), metricCodes, sensitivities, statuses, chunkTypes,
                        docType, tags, filters.getOwnerId(), offset, pageSize);

        SearchResultVO result = new SearchResultVO();
        result.setQuery(query);
        result.setMode(mode);
        result.setList(new ArrayList<>());
        result.setCitations(new ArrayList<>());
        result.setTotal((int) Math.min(total, Integer.MAX_VALUE));
        // P0 不做二次召回：没有关键词命中时提示前端放宽条件
        result.setFallback(total == 0);
        if (hits.isEmpty()) {
            return result;
        }

        List<Long> chunkIds = hits.stream()
                .map(ChunkSearchHit::getChunkId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        Map<Long, RqChunk> chunkMap = chunkMapper.selectBatchIds(chunkIds).stream()
                .collect(Collectors.toMap(RqChunk::getId, Function.identity()));

        List<Long> documentIds = chunkMap.values().stream()
                .map(RqChunk::getDocumentId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        Map<Long, RqDocument> documentMap = documentIds.isEmpty()
                ? Map.of()
                : documentMapper.selectBatchIds(documentIds).stream()
                        .collect(Collectors.toMap(RqDocument::getId, Function.identity()));

        Set<String> statusSet = Set.copyOf(statuses);
        for (ChunkSearchHit hit : hits) {
            RqChunk chunk = chunkMap.get(hit.getChunkId());
            if (chunk == null) {
                continue;
            }
            RqDocument document = documentMap.get(chunk.getDocumentId());
            if (document == null
                    || !Objects.equals(chunk.getVersion(), document.getCurrentVersion())
                    || !statusSet.contains(document.getStatus())) {
                // 检索与回表之间文档被删除 / 发布新版本时直接丢弃，避免返回悬空引用
                continue;
            }
            result.getList().add(toSearchHit(chunk, document, hit.getScore(), query));
            result.getCitations().add(toCitation(chunk, document, hit.getScore()));
        }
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
     * metricCodes 需要转成 JSON 字符串字面量（含引号），才能直接传给 JSON_CONTAINS。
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
            result.add("\"" + code + "\"");
            if (result.size() >= MAX_METRIC_CODES) {
                break;
            }
        }
        return new ArrayList<>(result);
    }
}
