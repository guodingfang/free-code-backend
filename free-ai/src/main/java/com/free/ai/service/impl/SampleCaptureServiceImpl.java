package com.free.ai.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.client.page.PageSchemaClient;
import com.free.ai.model.document.AiGenMetric;
import com.free.ai.model.document.AiGenSample;
import com.free.ai.model.document.AiQualityCandidate;
import com.free.ai.model.document.AiMessageDoc;
import com.free.ai.repository.AiGenMetricRepository;
import com.free.ai.repository.AiGenSampleRepository;
import com.free.ai.repository.AiMessageRepository;
import com.free.ai.service.CandidateService;
import com.free.ai.service.SampleCaptureService;
import com.free.ai.support.AiJson;
import com.free.common.schema.SchemaDiff;
import com.free.common.schema.SchemaFacts;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 协作样本采集实现。
 * <p>
 * 三条纪律见接口注释。实现上最关键的一条：**任何异常都在这里吞掉**。
 * 采集挂在页面保存与采纳上报上，它失败绝不能让用户存不了页面。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SampleCaptureServiceImpl implements SampleCaptureService {

    /** prompt 去重取前 120 字：需求原文后面常常跟着一长串补充，按全文比永远去不了重 */
    private static final int PROMPT_HASH_CHARS = 120;

    private final AiGenSampleRepository sampleRepository;
    private final AiMessageRepository messageRepository;
    private final AiGenMetricRepository metricRepository;
    private final CandidateService candidateService;
    private final PageSchemaClient pageSchemaClient;
    private final AiJson aiJson;

    @Override
    public Map<String, Object> capture(String messageId, String pageId, String adoption,
                                       String traceId) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("captured", false);
        if (!StringUtils.hasText(pageId)) {
            result.put("reason", "no_pageId");
            return result;
        }
        try {
            // ---- 1. 最终版（必需）
            JsonNode finalSchema = pageSchemaClient.fetch(pageId);
            if (finalSchema == null) {
                result.put("reason", "page_not_found");
                return result;
            }
            SchemaFacts finalFacts = SchemaFacts.of(finalSchema);

            // ---- 2. AI 初稿（可缺：手搭页面没有）
            JsonNode aiSchema = null;
            AiMessageDoc message = null;
            if (StringUtils.hasText(messageId)) {
                message = messageRepository.findById(messageId).orElse(null);
                aiSchema = parseSchema(message);
            }
            SchemaFacts aiFacts = aiSchema == null ? null : SchemaFacts.of(aiSchema);
            SchemaDiff diff = SchemaDiff.of(aiFacts, finalFacts);

            // ---- 3. 需求原文
            // **必须清洗注入**：实测 463 条 user 消息里 384 条尾部带着
            // 「[额外要求] 页面只保留一个图表网格…」这类注入文本（老 bug 留下的）。
            // 不清洗的话，这些会被当成"用户原话"进入 promptHash 与候选题面 ——
            // 那道题问的就变成了两次生成叠加之后的东西。
            String prompt = message == null ? null : cleanPrompt(userPromptOf(message));
            String conversationId = message == null ? null : message.getConversationId();

            // ---- 4. 信号
            AiGenMetric metric = locateMetric(messageId, traceId, conversationId);
            String source = sourceOf(metric, messageId, traceId);

            // ---- 5. 配对可信度（防"把两个无关页面当成一对"）
            String aiPageId = aiSchema == null ? null : aiSchema.path("pageId").asText(null);
            int aiElements = countElements(aiSchema);
            int finalElements = countElements(finalSchema);
            String scene = message == null ? null : message.getScene();
            String pairingNote = checkPairing(aiPageId, pageId, scene, aiElements, finalElements);

            // ---- 6. 落库（幂等）
            String dedupKey = dedupKey(aiSchema == null && !StringUtils.hasText(messageId)
                    ? "manual|" + pageId : messageId + "|" + pageId);
            AiGenSample sample = sampleRepository.findByDedupKey(dedupKey)
                    .orElseGet(AiGenSample::new);
            LocalDateTime now = LocalDateTime.now();
            if (sample.getId() == null) {
                sample.setCreatedAt(now);
            }
            sample.setDedupKey(dedupKey);
            sample.setMessageId(messageId);
            sample.setTraceId(traceId);
            sample.setConversationId(conversationId);
            sample.setPageId(pageId);
            if (StringUtils.hasText(prompt)) {
                sample.setPrompt(prompt);
                sample.setPromptHash(promptHash(prompt));
            }
            sample.setScene(scene);
            sample.setAiFactsJson(aiFacts == null ? null : write(aiFacts.toMap()));
            sample.setFinalFactsJson(write(finalFacts.toMap()));
            sample.setDiffJson(aiFacts == null ? null : write(diff.toMap()));
            sample.setMagnitude(diff.magnitude());
            sample.setDiffSummary(diff.summary());
            sample.setAiSchemaPageId(aiPageId);
            sample.setAiElementCount(aiElements);
            sample.setFinalElementCount(finalElements);
            sample.setPairingOk(pairingNote == null);
            sample.setPairingNote(pairingNote);
            sample.setAdoption(adoption);
            sample.setSource(source);
            if (metric != null) {
                sample.setErrorCount(metric.getErrorCount());
                sample.setWarningCount(metric.getWarningCount());
            }
            if (sample.getStatus() == null) {
                sample.setStatus(AiGenSample.STATUS_OBSERVED);
            }
            sample.setUpdatedAt(now);
            save(sample);

            result.put("captured", true);
            result.put("sampleId", sample.getId());
            result.put("magnitude", diff.magnitude());
            result.put("hasAiDraft", aiFacts != null);
            return result;
        } catch (RuntimeException e) {
            // 旁路：绝不外抛
            log.warn("采集协作样本失败 messageId={} pageId={}: {}", messageId, pageId, e.getMessage());
            result.put("reason", "error:" + e.getMessage());
            return result;
        }
    }

    @Override
    public Map<String, Object> registerManual(String pageId, String prompt, Long moduleId) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("captured", false);
        if (!StringUtils.hasText(pageId) || !StringUtils.hasText(prompt)) {
            result.put("reason", "pageId 与 prompt 都必填");
            return result;
        }
        try {
            JsonNode schema = pageSchemaClient.fetch(pageId);
            if (schema == null) {
                result.put("reason", "page_not_found");
                return result;
            }
            SchemaFacts finalFacts = SchemaFacts.of(schema);
            LocalDateTime now = LocalDateTime.now();

            String dedupKey = "manual|" + pageId;
            AiGenSample sample = sampleRepository.findByDedupKey(dedupKey)
                    .orElseGet(AiGenSample::new);
            if (sample.getId() == null) {
                sample.setCreatedAt(now);
            }
            sample.setDedupKey(dedupKey);
            sample.setPageId(pageId);
            sample.setPrompt(prompt.trim());
            sample.setPromptHash(promptHash(prompt));
            sample.setModuleId(moduleId);
            // 手搭页面：没有初稿 → aiFacts 与 diff 都为空。
            // 这是逻辑上无法绕过的：没有初稿就没有"人改了什么"，
            // 所以这类样本只能派生正向断言（有什么），派生不出 negative。
            sample.setAiFactsJson(null);
            sample.setFinalFactsJson(write(finalFacts.toMap()));
            sample.setDiffJson(null);
            sample.setMagnitude(0);
            sample.setDiffSummary("手搭页面，无 AI 初稿可比");
            sample.setSource(AiGenSample.SOURCE_MANUAL);
            sample.setStatus(AiGenSample.STATUS_OBSERVED);
            sample.setUpdatedAt(now);
            save(sample);

            // ---- 立即派生候选
            // 人点「登记为考题」是**明确意图**：他就是在说"这个页面要当考题"。
            // 如果只落一条样本、等定时扫描或等人去点「生成候选」，
            // 表现就是"登记完什么都没出现"，他会认为没生效（实测就是这个问题）。
            // 派生规则与自动扫描完全一致，差别只在"谁来发起"。
            Map<String, Object> candidate = null;
            try {
                candidate = candidateService.deriveFromSample(sample.getId());
            } catch (RuntimeException e) {
                // 派生失败不影响登记本身：样本人已经在库里了
                log.warn("登记后派生候选失败 sample={}: {}", sample.getId(), e.getMessage());
            }

            result.put("captured", true);
            result.put("sampleId", sample.getId());
            result.put("source", AiGenSample.SOURCE_MANUAL);
            // 带上待审总数：前端登记完可以直接提示「候选已有 N 条」，
            // 不必等用户去评测页才发现。
            try {
                Object counts = candidateService.stats().get("counts");
                Object pending = counts instanceof java.util.Map<?, ?> map
                        ? map.get(AiQualityCandidate.STATUS_CANDIDATE) : null;
                result.put("pendingCandidates", pending == null ? 0 : pending);
            } catch (RuntimeException e) {
                // 计数取不到不影响登记结果
                result.put("pendingCandidates", null);
            }
            if (candidate != null) {
                result.put("candidateId", candidate.get("id"));
                // 直接把派生出的断言也带回去：前端可以当场预览"这题会考什么"，
                // 不必再跳一次详情接口
                result.put("expect", candidate.get("expect"));
                result.put("expectNotes", candidate.get("expectNotes"));
                result.put("gaps", candidate.get("gaps"));
                result.put("note", "已派生候选题，去「评测 → 题库」顶部「待审候选」确认后才会进题库");
            } else {
                result.put("note", "样本已登记，但未能派生候选（请检查候选列表或日志）");
            }
            return result;
        } catch (RuntimeException e) {
            log.warn("手动登记样本失败 pageId={}: {}", pageId, e.getMessage());
            result.put("reason", "error:" + e.getMessage());
            return result;
        }
    }

    @Override
    public Map<String, Object> markPublished(String pageId) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (!StringUtils.hasText(pageId)) {
            result.put("updated", 0);
            return result;
        }
        try {
            List<AiGenSample> samples = sampleRepository.findByPageIdOrderByUpdatedAtDesc(pageId);
            for (AiGenSample sample : samples) {
                sample.setPublished(true);
                sample.setUpdatedAt(LocalDateTime.now());
            }
            if (!samples.isEmpty()) {
                sampleRepository.saveAll(samples);
            }
            result.put("updated", samples.size());
            return result;
        } catch (RuntimeException e) {
            log.warn("标记样本已发布失败 pageId={}: {}", pageId, e.getMessage());
            result.put("updated", 0);
            return result;
        }
    }

    @Override
    public List<Map<String, Object>> list(String source, String status, int limit) {
        int cap = Math.max(1, Math.min(limit <= 0 ? 50 : limit, 200));
        List<AiGenSample> rows;
        try {
            rows = sampleRepository
                    .findTop1000ByCreatedAtAfterOrderByCreatedAtDesc(LocalDateTime.now().minusYears(10));
        } catch (RuntimeException e) {
            log.warn("读取样本列表失败: {}", e.getMessage());
            return List.of();
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (AiGenSample sample : rows) {
            if (StringUtils.hasText(source) && !source.equals(sample.getSource())) {
                continue;
            }
            if (StringUtils.hasText(status) && !status.equals(sample.getStatus())) {
                continue;
            }
            if (result.size() >= cap) {
                break;
            }
            result.add(view(sample));
        }
        return result;
    }

    /** 样本 → 对外视图（不返回两份 facts 原文，只给摘要与关键判定） */
    private Map<String, Object> view(AiGenSample sample) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", sample.getId());
        row.put("pageId", sample.getPageId());
        row.put("messageId", sample.getMessageId());
        row.put("traceId", sample.getTraceId());
        row.put("scene", sample.getScene());
        row.put("prompt", sample.getPrompt());
        row.put("source", sample.getSource());
        row.put("status", sample.getStatus());
        row.put("adoption", sample.getAdoption());
        row.put("published", sample.isPublished());
        row.put("magnitude", sample.getMagnitude());
        row.put("diffSummary", sample.getDiffSummary());
        // 有没有初稿决定"能不能派生 negative 断言"，这是人最该看到的一个布尔
        row.put("hasAiDraft", StringUtils.hasText(sample.getAiFactsJson()));
        row.put("pairingOk", sample.isPairingOk());
        row.put("pairingNote", sample.getPairingNote());
        row.put("aiElementCount", sample.getAiElementCount());
        row.put("finalElementCount", sample.getFinalElementCount());
        row.put("candidateId", sample.getCandidateId());
        row.put("createdAt", sample.getCreatedAt());
        return row;
    }

    @Override
    public Map<String, Object> stats() {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            result.put("total", sampleRepository.count());
            result.put("user", sampleRepository.countBySource(AiGenSample.SOURCE_USER));
            result.put("eval", sampleRepository.countBySource(AiGenSample.SOURCE_EVAL));
            result.put("manual", sampleRepository.countBySource(AiGenSample.SOURCE_MANUAL));
            Map<String, Object> byStatus = new LinkedHashMap<>();
            for (String status : List.of(AiGenSample.STATUS_OBSERVED,
                    AiGenSample.STATUS_CANDIDATE, AiGenSample.STATUS_ACCEPTED,
                    AiGenSample.STATUS_REJECTED)) {
                byStatus.put(status, sampleRepository.countByStatus(status));
            }
            result.put("status", byStatus);
            // 「有初稿」的比例：只有这些样本能派生 negative 断言，直接决定飞轮有没有料
            long withDraft = sampleRepository
                    .findTop1000ByCreatedAtAfterOrderByCreatedAtDesc(LocalDateTime.now().minusYears(10))
                    .stream().filter(item -> item.getAiFactsJson() != null).count();
            result.put("withAiDraft", withDraft);
        } catch (RuntimeException e) {
            result.put("available", false);
            result.put("reason", e.getMessage());
        }
        return result;
    }

    // ------------------------------------------------------------------ 内部

    /**
     * 清洗需求原文：去掉注入块。
     * <p>
     * <b>为什么必须做</b>：实测 <b>463 条 user 消息里 384 条</b>尾部带着
     * 「[额外要求] 页面只保留一个图表网格…」这类文本 —— 那是注入早期版本直接改写
     * 用户消息留下的（后来改成只进 addendum，但历史数据已经脏了）。
     * <p>
     * 不清洗会连锁出三个问题：
     * <ul>
     *   <li>promptHash 把这些当成不同的需求，候选去重失效；</li>
     *   <li>候选题面变成"用户说了 A，然后系统又说 B"的叠加物，人无法判断在考什么；</li>
     *   <li>那些注入文本本身会变成"需求"，被测断言反向绑死。</li>
     * </ul>
     * 只切掉已知的注入段头，不做通用正则替换 —— 不知道的格式宁可留着让人看见。
     */
    static String cleanPrompt(String prompt) {
        if (!StringUtils.hasText(prompt)) {
            // 空白串归一成 null：否则它会被当成"有 prompt"继续往下走，
            // 造出一条 promptHash 为空的样本
            return null;
        }
        String result = prompt;
        for (String marker : new String[]{"[额外要求]", "[本平台已知缺陷", "[同类页面的参考结构]"}) {
            int at = result.indexOf(marker);
            if (at >= 0) {
                result = result.substring(0, at);
            }
        }
        result = result.trim();
        return result.isEmpty() ? null : result;
    }

    /** 元素数：elementsMap 优先（编辑器实际渲染用的），回落 elements */
    private static int countElements(JsonNode schema) {
        if (schema == null || !schema.isObject()) {
            return 0;
        }
        JsonNode map = schema.path("elementsMap");
        if (map.isObject() && !map.isEmpty()) {
            return map.size();
        }
        JsonNode array = schema.path("elements");
        return array.isArray() ? array.size() : 0;
    }

    /**
     * 判断这次配对可不可信。
     * <p>
     * 采集靠 (messageId, pageId) 把两版配起来，但**前端上报的 pageId 可能是错的**
     * （用户另存了一份、或报错了 id）。一旦配错，diff 就是两个无关页面的差 ——
     * 会派生出一堆垃圾规则和垃圾题，而它们在界面上看起来完全正常。
     *
     * <h3>两条判据</h3>
     * <ol>
     *   <li><b>page_modify 必须指向同一个页面</b>：修改场景下 AI 输出的 schema 会带回
     *       目标页 id，如果它与上报的 pageId 不一致，说明配错了；</li>
     *   <li><b>最终版不能比初稿大太多</b>：超过 3 倍元素数时，几乎可以确定
     *       这不是"人改了初稿"，而是"两个不同页面"。实测踩到过 ——
     *       初稿 3 个元素、最终版 24 个，diff 报出 41 处改动，全部是垃圾。</li>
     * </ol>
     * 判据刻意保守：宁可少采几条，也不要在池子里混进错配的样本。
     *
     * @return {@code null} 表示可信；否则返回原因
     */
    static String checkPairing(String aiPageId, String pageId, String scene,
                               int aiElements, int finalElements) {
        if (aiElements == 0) {
            // 初稿解析不出元素数：没有可比对象，谈不上配错
            return null;
        }
        boolean modify = "page_modify".equals(scene);
        if (modify && StringUtils.hasText(aiPageId) && StringUtils.hasText(pageId)
                && !aiPageId.equals(pageId)) {
            return "page_modify 的初稿指向页面 " + aiPageId + "，但上报的是 " + pageId
                    + "：不是同一页面，diff 不可用";
        }
        // 3 倍阈值：正常编辑不会把元素数翻三倍（那已经是重做了）
        if (finalElements > aiElements * 3 && finalElements - aiElements > 8) {
            return "最终版 " + finalElements + " 个元素 vs 初稿 " + aiElements
                    + " 个：相差过多，疑似不是同一页面的前后版本";
        }
        return null;
    }

    /**
     * 从助手消息里解析出 schema。
     * <p>
     * 生成结果是 {@code {"type":"full","schema":{...}}}。三种页面场景
     * （page_generate / page_modify / page_generate_from_plan）**都输出完整 schema**，
     * 已实测（page_modify 也是 34KB 完整体，不是 patch），所以不需要按场景分支。
     */
    private JsonNode parseSchema(AiMessageDoc message) {
        if (message == null || !StringUtils.hasText(message.getContent())) {
            return null;
        }
        try {
            JsonNode root = aiJson.tryRead(message.getContent());
            if (root == null) {
                return null;
            }
            JsonNode schema = root.path("schema");
            if (schema.isObject()) {
                return schema;
            }
            // 兼容：极少数历史消息直接存了 schema 本体
            return root.path("elementsMap").isObject() ? root : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** 需求原文：取同会话里紧邻的那条 user 消息 */
    private String userPromptOf(AiMessageDoc assistant) {
        try {
            List<AiMessageDoc> messages =
                    messageRepository.findByConversationIdOrderByCreatedAtAsc(
                            assistant.getConversationId());
            String latest = null;
            for (AiMessageDoc message : messages) {
                if ("user".equals(message.getRole()) && StringUtils.hasText(message.getContent())) {
                    latest = message.getContent();
                }
                if (assistant.getId() != null && assistant.getId().equals(message.getId())) {
                    break;
                }
            }
            return latest;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** 定位同一次生成的埋点，用来取 errorCount / warningCount / source */
    private AiGenMetric locateMetric(String messageId, String traceId, String conversationId) {
        try {
            if (StringUtils.hasText(messageId)) {
                List<AiGenMetric> rows = metricRepository.findByMessageIdOrderByCreatedAtDesc(messageId);
                if (!rows.isEmpty()) {
                    return rows.get(0);
                }
            }
            if (StringUtils.hasText(traceId)) {
                List<AiGenMetric> rows = metricRepository.findByTraceIdOrderByCreatedAtDesc(traceId);
                if (!rows.isEmpty()) {
                    return rows.get(0);
                }
            }
            if (StringUtils.hasText(conversationId)) {
                List<AiGenMetric> rows = metricRepository.findByConversationIdOrderByCreatedAtDesc(
                        conversationId);
                if (!rows.isEmpty()) {
                    return rows.get(0);
                }
            }
        } catch (RuntimeException e) {
            // 取不到不影响采集，只是少了错误数
        }
        return null;
    }

    /**
     * 判定来源。
     * <p>
     * 优先用埋点上的 {@code source}（那次生成实际是用户还是评测）；
     * 缺字段的历史数据按 traceId 兜底 —— 真实用户生成由 Agent 发起，一定带 runId，
     * free-eval 直接调生成接口，不带。
     */
    private String sourceOf(AiGenMetric metric, String messageId, String traceId) {
        if (metric != null && StringUtils.hasText(metric.getSource())) {
            return metric.getSource();
        }
        return StringUtils.hasText(traceId)
                ? AiGenSample.SOURCE_USER : AiGenSample.SOURCE_EVAL;
    }

    /**
     * prompt 指纹。
     * <p>
     * 取前 120 字 + 长度：需求原文后面常跟着"另外再加个 XX"这类长尾，
     * 按全文比会把同一需求判成不同需求，候选去重就失效了。
     * 用 {@code hashCode} 而不是 SHA：这里只用于去重分桶，不需要抗碰撞。
     */
    private static String promptHash(String prompt) {
        String normalized = prompt.replaceAll("\\s+", " ").trim();
        String head = normalized.length() <= PROMPT_HASH_CHARS
                ? normalized : normalized.substring(0, PROMPT_HASH_CHARS);
        return Integer.toHexString(head.hashCode()) + "-" + normalized.length();
    }

    private static String dedupKey(String raw) {
        return raw.length() <= 200 ? raw : raw.substring(0, 200);
    }

    private void save(AiGenSample sample) {
        try {
            sampleRepository.save(sample);
        } catch (DuplicateKeyException e) {
            // 并发保存同一对 (messageId, pageId)：后来者覆盖，不报错
            sampleRepository.findByDedupKey(sample.getDedupKey()).ifPresent(existing -> {
                sample.setId(existing.getId());
                sample.setCreatedAt(existing.getCreatedAt());
                sampleRepository.save(sample);
            });
        }
    }

    private String write(Map<String, Object> map) {
        try {
            return aiJson.write(map);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
