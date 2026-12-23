package com.free.knowledge.service.impl;

import com.free.knowledge.model.document.GenExemplarDoc;
import com.free.knowledge.model.dto.ExemplarListDTO;
import com.free.knowledge.model.vo.ExemplarVO;
import com.free.common.constant.ResultCode;
import com.free.common.core.PageResult;
import com.free.common.exception.BusinessException;
import com.free.knowledge.repository.GenExemplarRepository;
import com.free.knowledge.service.GenExemplarService;
import com.free.knowledge.service.support.PageSchemaExtractor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 范例池实现。
 * <p>
 * 检索打分（全部可解释，便于排查为什么给了这一条）：
 * <pre>
 * score = 0.55 × 需求 bigram 重叠   （主信号：这条需求的写法像不像）
 *       + 0.30 × 元素类型交集比     （辅助：页面结构是否同类）
 *       + 0.15 × 质量分
 *       + 0.10 × 同模块加成
 * </pre>
 * 低于 {@link #MIN_SCORE} 直接丢弃 —— 宁可不给范例，也不要给不相关的范例，
 * 后者会把模型带偏（参考页面选样那次就是踩了这个坑）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GenExemplarServiceImpl implements GenExemplarService {

    /** 相关度下限；短需求重叠率天然偏低，所以门槛不能设太高 */
    private static final double MIN_SCORE = 0.18;
    /** 池子上限：超过就按质量分截断，避免每次检索全表扫描太大 */
    private static final int MAX_POOL = 2000;
    private static final int MAX_INGEST = 2000;
    private static final int PROMPT_MAX_CHARS = 500;
    /** 同一需求最多留几条可用范例（检索按需求只取一条，留两条是为了有替代可选） */
    private static final int MAX_PER_PROMPT = 2;
    /** 注入段标记，与 free-ai 的 SampleCaptureServiceImpl#cleanPrompt 同口径 */
    private static final String[] INJECTION_MARKERS =
            {"[额外要求]", "[本平台已知缺陷", "[同类页面的参考结构]"};

    private final GenExemplarRepository repository;
    private final PageSchemaExtractor schemaExtractor;

    @Override
    @SuppressWarnings("unchecked")
    public Map<String, Object> ingest(List<Map<String, Object>> items) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (items == null || items.isEmpty()) {
            result.put("written", 0);
            result.put("skipped", 0);
            return result;
        }
        int written = 0;
        int skipped = 0;
        int limit = Math.min(items.size(), MAX_INGEST);
        for (int index = 0; index < limit; index++) {
            Map<String, Object> item = items.get(index);
            if (item == null) {
                skipped++;
                continue;
            }
            try {
                if (upsertOne(item)) {
                    written++;
                } else {
                    skipped++;
                }
            } catch (RuntimeException e) {
                skipped++;
                log.warn("范例入库失败: {}", e.getMessage());
            }
        }
        if (items.size() > MAX_INGEST) {
            log.warn("范例上报超上限，已截断：{} > {}", items.size(), MAX_INGEST);
        }
        result.put("written", written);
        result.put("skipped", skipped);
        result.put("truncated", items.size() > MAX_INGEST);
        return result;
    }

    @SuppressWarnings("unchecked")
    private boolean upsertOne(Map<String, Object> item) {
        String prompt = cleanPrompt(text(item.get("prompt")));
        Object schema = item.get("schema");
        if (!StringUtils.hasText(prompt) || !(schema instanceof Map)) {
            return false;
        }
        Map<String, Object> schemaMap = (Map<String, Object>) schema;
        PageSchemaExtractor.Extracted extracted = schemaExtractor.extract(schemaMap);
        String hash = extracted.schemaHash();
        if (!StringUtils.hasText(hash)) {
            return false;
        }
        GenExemplarDoc existing = repository.findBySchemaHash(hash);
        if (existing != null) {
            // 同一份 schema 只留一条：重复挖掘不该让池子虚增
            return false;
        }
        String source = sourceOf(item);
        String signature = promptSignature(prompt);
        if (!admitBySignature(signature, source)) {
            return false;
        }
        GenExemplarDoc doc = new GenExemplarDoc();
        doc.setPrompt(prompt.length() > PROMPT_MAX_CHARS ? prompt.substring(0, PROMPT_MAX_CHARS) : prompt);
        doc.setPromptSignature(signature);
        doc.setModuleId(asLong(item.get("moduleId"), extracted.moduleId()));
        doc.setSourceRunId(text(item.get("sourceRunId")));
        // 来源必须记：实测 172 条里 101 条是评测跑出来的（去重后只有 11 个需求，
        // 就是现有题库那 11 条题被反复跑了多轮）。不区分来源时这个池子看起来"很丰富"，
        // 实际全是复制品 —— few-shot 检索也会被这些复制品占满。
        doc.setSource(source);
        doc.setScene(text(item.get("scene")));
        doc.setSummary(extracted.summary());
        doc.setElementTypes(extracted.elementTypes());
        doc.setApiCodes(extracted.apiCodes());
        doc.setDictTypes(extracted.dictTypes());
        doc.setVariableCodes(extracted.variableCodes());
        doc.setDataSourceCodes(extracted.dataSourceCodes());
        doc.setComponentCount(extracted.componentCount());
        doc.setSchema(schemaMap);
        doc.setSchemaHash(hash);
        doc.setQuality(qualityOf(item));
        doc.setHitCount(0);
        doc.setEnabled(true);
        doc.setCreatedAt(LocalDateTime.now());
        repository.save(doc);
        return true;
    }

    /**
     * 同一需求限量：最多 {@link #MAX_PER_PROMPT} 条可用范例；用户样本优先。
     * <p>
     * 已经满额且其中还有非用户样本时，新来的用户样本会顶掉价值最低的一条：
     * 先顶 unknown、再顶 eval；同来源里先顶质量低、命中少的。
     * 顶掉只是**下架**（enabled=false），不删数据，命中计数仍然留在库里。
     *
     * @return true = 允许继续落库；false = 该需求已满额，本次跳过
     */
    private boolean admitBySignature(String signature, String source) {
        List<GenExemplarDoc> samePrompt = repository.findByPromptSignature(signature);
        if (samePrompt == null || samePrompt.isEmpty()) {
            return true;
        }
        List<GenExemplarDoc> present = samePrompt.stream()
                .filter(doc -> Boolean.TRUE.equals(doc.getEnabled()))
                .toList();
        if (present.size() < MAX_PER_PROMPT) {
            return true;
        }
        if (!GenExemplarDoc.SOURCE_USER.equals(source)) {
            return false;
        }
        // 排序后最后一个就是价值最低的（用户 < eval < unknown；同来源质量低、命中少靠后）
        Comparator<GenExemplarDoc> betterFirst = Comparator
                .comparingInt((GenExemplarDoc doc) -> sourceRank(doc.getSource()))
                .thenComparing(Comparator.comparingDouble(
                        (GenExemplarDoc doc) -> doc.getQuality() == null ? 0d : doc.getQuality()).reversed())
                .thenComparing(Comparator.comparingInt(
                        (GenExemplarDoc doc) -> doc.getHitCount() == null ? 0 : doc.getHitCount()).reversed());
        GenExemplarDoc replaceable = present.stream()
                .filter(doc -> !GenExemplarDoc.SOURCE_USER.equals(doc.getSource()))
                .max(betterFirst)
                .orElse(null);
        if (replaceable == null) {
            return false;
        }
        replaceable.setEnabled(false);
        repository.save(replaceable);
        return true;
    }

    private static int sourceRank(String source) {
        if (GenExemplarDoc.SOURCE_USER.equals(source)) {
            return 0;
        }
        return GenExemplarDoc.SOURCE_EVAL.equals(source) ? 1 : 2;
    }

    /**
     * 来源：上报方显式给的优先，否则按 sourceRunId 推断。
     * <p>
     * 无 {@code source} 字段时按 {@code sourceRunId} 兜底的理由：
     * 真实用户生成由 Agent 发起，一定带 runId；free-eval 直接调生成接口，不带。
     * 两者都缺时给 {@code unknown} —— 编一个 {@code user} 会让统计虚高。
     */
    private static String sourceOf(Map<String, Object> item) {
        String declared = text(item.get("source"));
        if (GenExemplarDoc.SOURCE_USER.equals(declared)
                || GenExemplarDoc.SOURCE_EVAL.equals(declared)) {
            return declared;
        }
        String runId = text(item.get("sourceRunId"));
        return StringUtils.hasText(runId) ? GenExemplarDoc.SOURCE_USER : GenExemplarDoc.SOURCE_UNKNOWN;
    }

    /**
     * 质量分：零错误基础 1.0，警告越多略降。
     * <p>
     * 不按「有多少组件」打分 —— 复杂不等于更好，反而更难迁移。
     */
    private double qualityOf(Map<String, Object> item) {
        int warnings = asInt(item.get("warningCount"));
        double quality = 1.0 - Math.min(0.3, warnings * 0.03);
        return Math.round(quality * 1000d) / 1000d;
    }

    @Override
    public List<GenExemplarDoc> search(String prompt, Long moduleId, int limit) {
        int cap = Math.max(1, Math.min(limit, 4));
        String cleanedPrompt = cleanPrompt(prompt);
        if (cleanedPrompt == null) {
            return List.of();
        }
        List<GenExemplarDoc> pool = repository.findByEnabledTrueOrderByQualityDesc();
        if (pool.isEmpty()) {
            return List.of();
        }
        if (pool.size() > MAX_POOL) {
            pool = pool.subList(0, MAX_POOL);
        }
        Set<String> queryBigrams = bigrams(cleanedPrompt);
        List<Scored> scored = new ArrayList<>();
        for (GenExemplarDoc doc : pool) {
            double score = score(queryBigrams, doc, moduleId);
            if (score >= MIN_SCORE) {
                scored.add(new Scored(doc, score));
            }
        }
        scored.sort(Comparator.comparingDouble(Scored::score).reversed());
        List<GenExemplarDoc> result = new ArrayList<>();
        // 同一需求的重复样本只取一条：池子里大部分是重复的（实测 186 条只对应 35 个需求，
        // 其中 112 条是评测把同一批题反复跑出来的）。
        // 指纹用清洗后的 prompt 计算：历史数据尾部带着 [额外要求] 等注入段，
        // 不清洗会把同一需求算成两个指纹，去重直接失效。
        Set<String> seenPrompts = new HashSet<>();
        for (Scored item : scored) {
            if (result.size() >= cap) {
                break;
            }
            String signature = promptSignature(item.doc().getPrompt());
            if (!seenPrompts.add(signature)) {
                continue;
            }
            result.add(item.doc());
        }
        return result;
    }

    /**
     * 需求指纹：清洗掉注入段、去掉空白后取前 60 字。
     * <p>
     * 不做语义去重（那需要向量或 LLM，与"检索要快、要可解释"冲突）。
     * 前 60 字足够区分"做一个营收查询页…"与"做一个持仓明细页…"，
     * 又能把同一需求后面跟的长尾差异合并掉。
     */
    static String promptSignature(String prompt) {
        String cleaned = cleanPrompt(prompt);
        if (cleaned == null) {
            return "";
        }
        String flat = cleaned.replaceAll("\\s+", "");
        return flat.length() <= 60 ? flat : flat.substring(0, 60);
    }

    /**
     * 清洗需求原文：切掉注入段。
     * <p>
     * 与 free-ai 的 {@code SampleCaptureServiceImpl#cleanPrompt} 保持同一份标记清单。
     * 实测 186 条范例里 115 条尾部的 prompt 带着 {@code [额外要求]} 等文本
     * （老版本注入直接改写用户消息留下的）。不切掉会连锁出三个问题：
     * 需求去重失效、检索打分被注入词污染、池子的「去重后需求数」虚高。
     */
    static String cleanPrompt(String prompt) {
        if (!StringUtils.hasText(prompt)) {
            return null;
        }
        String result = prompt;
        for (String marker : INJECTION_MARKERS) {
            int at = result.indexOf(marker);
            if (at >= 0) {
                result = result.substring(0, at);
            }
        }
        result = result.trim();
        return result.isEmpty() ? null : result;
    }

    private double score(Set<String> queryBigrams, GenExemplarDoc doc, Long moduleId) {
        Set<String> target = bigrams(cleanPrompt(doc.getPrompt()));
        int shared = sharedCount(queryBigrams, target);
        // 只共享一个 2-gram 基本是撞词（"完全按截图…" 与 "完全无关的…" 共享的只有「完全」），
        // 拿它当「相关」就是给模型看无关页面。短查询至少 1 个、正常长度至少 2 个才算相关。
        int required = queryBigrams.size() >= 5 ? 2 : 1;
        if (shared < required) {
            return 0;
        }
        double overlap = jaccard(queryBigrams, target);
        double typeOverlap = jaccard(queryBigrams, toBigrams(doc.getElementTypes()));
        double quality = doc.getQuality() == null ? 0.7 : doc.getQuality();
        double score = 0.55 * overlap + 0.30 * typeOverlap + 0.15 * quality;
        if (moduleId != null && moduleId.equals(doc.getModuleId())) {
            score += 0.10;
        }
        return score;
    }

    private static int sharedCount(Set<String> left, Set<String> right) {
        if (left.isEmpty() || right.isEmpty()) {
            return 0;
        }
        int shared = 0;
        for (String item : left) {
            if (right.contains(item)) {
                shared++;
            }
        }
        return shared;
    }

    private static double jaccard(Set<String> left, Set<String> right) {
        if (left.isEmpty() || right.isEmpty()) {
            return 0;
        }
        int intersection = 0;
        for (String item : left) {
            if (right.contains(item)) {
                intersection++;
            }
        }
        int union = left.size() + right.size() - intersection;
        return union == 0 ? 0 : (double) intersection / union;
    }

    /** 中文不做分词，用 2-gram 代替；英文/数字按原样 */
    private static Set<String> bigrams(String text) {
        if (!StringUtils.hasText(text)) {
            return Set.of();
        }
        String normalized = text.toLowerCase().replaceAll("[\\s，。、；：！？,.;:!?\"'（）()\\[\\]{}<>《》]+", "");
        Set<String> result = new LinkedHashSet<>();
        for (int index = 0; index + 2 <= normalized.length(); index++) {
            result.add(normalized.substring(index, index + 2));
        }
        return result;
    }

    /** 元素类型转成可比对的特征串（type 本身当一个词） */
    private static Set<String> toBigrams(List<String> types) {
        if (types == null || types.isEmpty()) {
            return Set.of();
        }
        Set<String> result = new HashSet<>();
        for (String type : types) {
            if (StringUtils.hasText(type)) {
                result.add(type.toLowerCase());
            }
        }
        return result;
    }

    @Override
    public Map<String, Object> stats() {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            List<GenExemplarDoc> all = repository.findByEnabledTrueOrderByQualityDesc();
            Set<Long> modules = new HashSet<>();
            long hits = 0;
            // 按来源分：这个数直接决定 few-shot 检索里"真人有几条可选"。
            // 不分的时候，172 条看起来很多，但去重后只有 11 个需求（全是评测跑出来的）。
            Map<String, Integer> bySource = new LinkedHashMap<>();
            bySource.put(GenExemplarDoc.SOURCE_USER, 0);
            bySource.put(GenExemplarDoc.SOURCE_EVAL, 0);
            bySource.put(GenExemplarDoc.SOURCE_UNKNOWN, 0);
            Set<String> distinctPrompts = new HashSet<>();
            for (GenExemplarDoc doc : all) {
                if (doc.getModuleId() != null) {
                    modules.add(doc.getModuleId());
                }
                hits += doc.getHitCount() == null ? 0 : doc.getHitCount();
                String source = doc.getSource() == null
                        ? GenExemplarDoc.SOURCE_UNKNOWN : doc.getSource();
                bySource.merge(source, 1, Integer::sum);
                String cleaned = cleanPrompt(doc.getPrompt());
                if (cleaned != null) {
                    distinctPrompts.add(cleaned);
                }
            }
            result.put("exemplarCount", all.size());
            // 去重后的需求数：它与 exemplarCount 的差距就是"重复率"
            result.put("distinctPrompts", distinctPrompts.size());
            result.put("bySource", bySource);
            result.put("moduleCount", modules.size());
            result.put("hitTotal", hits);
        } catch (RuntimeException e) {
            log.warn("范例池统计失败: {}", e.getMessage());
            result.put("exemplarCount", 0);
            result.put("distinctPrompts", 0);
            result.put("bySource", Map.of());
            result.put("moduleCount", 0);
            result.put("hitTotal", 0);
        }
        return result;
    }

    @Override
    public PageResult<ExemplarVO> list(ExemplarListDTO dto) {
        int pageNo = dto != null && dto.getPage() != null && dto.getPage() > 0 ? dto.getPage() : 1;
        int pageSize = dto != null && dto.getPageSize() != null
                ? Math.min(Math.max(dto.getPageSize(), 1), 100) : 20;
        String keyword = dto != null && StringUtils.hasText(dto.getKeyword())
                ? dto.getKeyword().trim().toLowerCase() : null;
        Long moduleId = dto == null ? null : dto.getModuleId();
        String source = dto != null && StringUtils.hasText(dto.getSource())
                ? dto.getSource().trim() : null;
        Boolean enabled = dto == null ? null : dto.getEnabled();

        List<GenExemplarDoc> all = repository.findAll();
        List<GenExemplarDoc> filtered = new ArrayList<>();
        for (GenExemplarDoc doc : all == null ? List.<GenExemplarDoc>of() : all) {
            if (doc == null) {
                continue;
            }
            if (enabled != null && !enabled.equals(Boolean.TRUE.equals(doc.getEnabled()))) {
                continue;
            }
            if (moduleId != null && !moduleId.equals(doc.getModuleId())) {
                continue;
            }
            if (source != null && !source.equals(doc.getSource())) {
                continue;
            }
            if (keyword != null && !matchesKeyword(doc, keyword)) {
                continue;
            }
            filtered.add(doc);
        }
        // 浏览顺序：质量分高的在前，其次命中次数多的，最后按入库时间新的在前
        filtered.sort(Comparator
                .comparing((GenExemplarDoc doc) -> doc.getQuality() == null ? 0d : doc.getQuality(),
                        Comparator.reverseOrder())
                .thenComparing(doc -> doc.getHitCount() == null ? 0 : doc.getHitCount(),
                        Comparator.reverseOrder())
                .thenComparing(doc -> doc.getCreatedAt() == null ? LocalDateTime.MIN : doc.getCreatedAt(),
                        Comparator.reverseOrder()));

        long start = (long) (pageNo - 1) * pageSize;
        if (start >= filtered.size()) {
            return PageResult.of(List.of(), filtered.size());
        }
        int from = (int) start;
        int to = Math.min(from + pageSize, filtered.size());
        List<ExemplarVO> rows = filtered.subList(from, to).stream()
                .map(doc -> ExemplarVO.from(doc, false))
                .toList();
        return PageResult.of(rows, filtered.size());
    }

    @Override
    public ExemplarVO detail(String id) {
        GenExemplarDoc doc = StringUtils.hasText(id)
                ? repository.findById(id.trim()).orElse(null) : null;
        if (doc == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "范例不存在: " + id);
        }
        return ExemplarVO.from(doc, true);
    }

    private static boolean matchesKeyword(GenExemplarDoc doc, String keyword) {
        String prompt = doc.getPrompt() == null ? "" : doc.getPrompt().toLowerCase();
        String summary = doc.getSummary() == null ? "" : doc.getSummary().toLowerCase();
        return prompt.contains(keyword) || summary.contains(keyword);
    }

    @Override
    public Map<String, Object> setEnabled(String id, boolean enabled) {
        Map<String, Object> result = new LinkedHashMap<>();
        GenExemplarDoc doc = repository.findById(id).orElse(null);
        if (doc == null) {
            throw new IllegalArgumentException("范例不存在");
        }
        doc.setEnabled(enabled);
        repository.save(doc);
        result.put("id", id);
        result.put("enabled", enabled);
        return result;
    }

    /** 记录一次命中，便于观察「哪些范例真的在用」 */
    @Override
    public void markHit(GenExemplarDoc doc) {
        try {
            doc.setHitCount((doc.getHitCount() == null ? 0 : doc.getHitCount()) + 1);
            doc.setLastHitAt(LocalDateTime.now());
            repository.save(doc);
        } catch (RuntimeException e) {
            log.debug("范例命中计数失败: {}", e.getMessage());
        }
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static Long asLong(Object value, Long fallback) {
        if (value == null) {
            return fallback;
        }
        try {
            return Long.parseLong(String.valueOf(value));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static int asInt(Object value) {
        if (value == null) {
            return 0;
        }
        try {
            return Integer.parseInt(String.valueOf(value));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private record Scored(GenExemplarDoc doc, double score) {
    }
}
