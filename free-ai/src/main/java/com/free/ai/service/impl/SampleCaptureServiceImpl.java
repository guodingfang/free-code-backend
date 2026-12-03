package com.free.ai.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.client.page.PageSchemaClient;
import com.free.ai.model.document.AiGenMetric;
import com.free.ai.model.document.AiGenSample;
import com.free.ai.model.document.AiQualityCandidate;
import com.free.ai.model.document.AiMessageDoc;
import com.free.ai.repository.AiGenMetricRepository;
import com.free.ai.repository.AiGenSampleRepository;
import com.free.ai.repository.AiQualityCandidateRepository;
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
    /** 登记时反查该页面的 AI 生成记录（决定有没有初稿） */
    private final AiQualityCandidateRepository candidateRepository;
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
        // ---- 0. 一个页面最多一道题：先进题库的就挡住，且**不做任何写入**
        //
        // 放在最前面而不是派生之后：否则会先落样本、再发现不能登记，
        // 留下一条"登记了但没候选"的半途状态，人下次来看又是一头雾水。
        // 挡的依据是 pageId（不是题面文字）—— 改措辞不该绕过这道闸。
        Map<String, Object> blocked = existingQuestionOf(pageId);
        if (blocked != null) {
            result.put("captured", false);
            result.put("reason", "already_in_library");
            result.put("blocked", "already_in_library");
            result.put("blockedReason", blocked.get("blockedReason"));
            result.put("candidateId", blocked.get("candidateId"));
            result.put("caseId", blocked.get("caseId"));
            result.put("note", "这个页面已经是一道题了，没有重复登记");
            return result;
        }
        try {
            // ---- 1. 先判断这个页面到底有没有 AI 初稿
            //
            // **这里曾经是错的**：原实现无条件把 aiFacts 置空，理由写的是
            // 「手搭页面没有初稿」。但人点「登记为考题」的真实场景里，
            // 最常见的是「agent 生成了页面 → 人手动改 → 登记成考题」——
            // 那个页面**有初稿**，只是登记接口没去查。
            // 结果界面上显示「手搭页面，无 AI 初稿可比」，diff 与 forbiddenTypes
            // 全部丢失，题目质量凭空降一档，而人完全看不出原因。
            //
            // 判据就是埋点：能按 pageId 反查到生成记录，就说明有初稿。
            AiGenMetric metric = latestMetricOfPage(pageId);
            String messageId = metric == null ? null : metric.getMessageId();

            AiGenSample sample;
            String mode;
            if (StringUtils.hasText(messageId)) {
                // 有生成记录 → 走**完整采集**（与自动采集同一条路径），
                // 这样 aiFacts / diff / forbiddenTypes 都能拿到。
                // 先清掉可能已经存在的「手搭」错误记录，否则会与新的成对样本并存。
                removeStaleManualSample(pageId);
                Map<String, Object> captured = capture(messageId, pageId,
                        metric.getAdoption(), metric.getTraceId());
                if (Boolean.TRUE.equals(captured.get("captured"))
                        && captured.get("sampleId") != null) {
                    sample = sampleRepository.findById(String.valueOf(captured.get("sampleId")))
                            .orElse(null);
                    mode = "paired";
                } else {
                    // 采集失败（页面读不到等）时退回手搭逻辑：
                    // 至少把题面记下来，不要让人白填一次
                    log.warn("登记时找到了生成记录 {} 但采集失败 {}，退回手搭模式",
                            messageId, captured.get("reason"));
                    sample = saveManualSample(pageId, prompt, moduleId);
                    mode = "manual";
                }
            } else {
                // 确实没有生成记录 → 真手搭页面
                sample = saveManualSample(pageId, prompt, moduleId);
                mode = "manual";
            }
            if (sample == null) {
                result.put("reason", "样本落库失败");
                return result;
            }

            // ---- 2. 人填的题面优先
            // capture 用的是对话里那条 user 消息的原话；而人在这里填的是
            // **他认可的题面**（可能更简洁、可能补了背景）。题面是人给的，就该以人为准。
            String wanted = prompt.trim();
            boolean promptChanged = !wanted.equals(sample.getPrompt());
            boolean sourceFixed = !AiGenSample.SOURCE_MANUAL.equals(sample.getSource());
            if (promptChanged) {
                sample.setPrompt(wanted);
                sample.setPromptHash(promptHash(wanted));
            }
            if (moduleId != null) {
                sample.setModuleId(moduleId);
            }
            if (promptChanged || sourceFixed || moduleId != null) {
                // source 标成 manual：它表示**这条是怎么进来的**（人主动登记），
                // 与原料来自哪无关。候选生成接受 user 与 manual 两种，
                // 而 eval（评测跑出来的）必须排除，所以这里不能留着 eval。
                sample.setSource(AiGenSample.SOURCE_MANUAL);
                sample.setUpdatedAt(LocalDateTime.now());
                sampleRepository.save(sample);
            }

            // ---- 3. 立即派生候选（人点登记就是明确意图，不等定时扫描）
            Map<String, Object> candidate = null;
            try {
                candidate = candidateService.deriveFromSample(sample.getId());
            } catch (RuntimeException e) {
                log.warn("登记后派生候选失败 sample={}: {}", sample.getId(), e.getMessage());
            }

            result.put("captured", true);
            result.put("sampleId", sample.getId());
            result.put("source", sample.getSource());
            result.put("mode", mode);
            // 明确告诉前端有没有初稿：这一个布尔直接决定题目能不能派生
            // 「不要有什么」，界面必须如实显示。
            result.put("hasAiDraft", StringUtils.hasText(sample.getAiFactsJson()));
            result.put("aiElementCount", sample.getAiElementCount());
            result.put("finalElementCount", sample.getFinalElementCount());
            result.put("diffSummary", sample.getDiffSummary());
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
                result.put("expect", candidate.get("expect"));
                result.put("expectNotes", candidate.get("expectNotes"));
                result.put("gaps", candidate.get("gaps"));
                result.put("note", "paired".equals(mode)
                        ? "找到了这个页面的 AI 初稿，已按「初稿 → 人改后」比对，"
                        + "可派生完整断言（含「不要有什么」）。去「评测 → 题库」顶部确认后进题库"
                        : "未找到该页面的 AI 生成记录，按手搭页面处理："
                        + "只能派生「要有什么」，派生不出「不要有什么」。"
                        + "去「评测 → 题库」顶部确认后进题库");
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

    /**
     * 这个页面是否已经是一道题（已进题库）。
     * <p>
     * <b>为什么必须有这道闸</b>：原来判重按 {@code promptHash}，只看题面文字 ——
     * 同一页面只要把题面改个措辞，就能生成新候选、再进题库一次。
     * 后果是题库里同一页面出现两道题：评测重复消耗、通过率重复计入，
     * 而列表上看起来是"两道不同的题"，没人会发现。
     *
     * @return {@code null} 表示还没进题库；否则返回 {candidateId, caseId, blockedReason}
     */
    private Map<String, Object> existingQuestionOf(String pageId) {
        try {
            for (AiQualityCandidate candidate : candidateRepository
                    .findByPageIdAndStatus(pageId, AiQualityCandidate.STATUS_ACCEPTED)) {
                if (!StringUtils.hasText(candidate.getCaseId())) {
                    continue;
                }
                Map<String, Object> info = new LinkedHashMap<>();
                info.put("candidateId", candidate.getId());
                info.put("caseId", candidate.getCaseId());
                info.put("blockedReason", "这个页面已经是一道题了（候选 " + candidate.getId()
                        + " → 题目 " + candidate.getCaseId()
                        + "）。要改这道题请去题库编辑它；要换掉它请先从题库删除再重新登记。");
                return info;
            }
        } catch (RuntimeException e) {
            // 查不到就当没进题库：宁可放过一次重复登记，也不要让人完全无法登记
            log.debug("按页面查已进题库的候选失败 pageId={}: {}", pageId, e.getMessage());
        }
        return null;
    }

    /** 该页面最近一次 AI 生成记录；没有则 null */
    private AiGenMetric latestMetricOfPage(String pageId) {
        try {
            List<AiGenMetric> rows = metricRepository.findByPageIdOrderByCreatedAtDesc(pageId);
            for (AiGenMetric row : rows) {
                // 只认带 messageId 的：没有 messageId 就取不回初稿，等于没有
                if (row != null && StringUtils.hasText(row.getMessageId())) {
                    return row;
                }
            }
        } catch (RuntimeException e) {
            log.debug("按页面查生成记录失败 pageId={}: {}", pageId, e.getMessage());
        }
        return null;
    }

    /**
     * 清掉该页面的「手搭」错误记录。
     * <p>
     * 早期版本把所有手动登记都记成 {@code manual|pageId} 且无初稿。
     * 现在能识别出初稿后会生成 {@code messageId|pageId} 的成对样本，
     * 两条并存的话，人会在列表里看到同一页面两个来源、其中一个永远"无初稿"。
     * <p>
     * 已经进了题库的候选**不动**（那是人确认过的成果，不该被悄悄撤掉），
     * 只删还在待审的 —— 它是基于"无初稿"这个错误前提派生的，留着会误导人两头比对。
     */
    private void removeStaleManualSample(String pageId) {
        try {
            String dedupKey = "manual|" + pageId;
            AiGenSample stale = sampleRepository.findByDedupKey(dedupKey).orElse(null);
            if (stale == null) {
                return;
            }
            if (StringUtils.hasText(stale.getAiFactsJson())) {
                // 已经有初稿了，说明这条本来就是成对样本，不用动
                return;
            }
            sampleRepository.deleteById(stale.getId());
            // 连带清掉它派生、但还没被接受的候选
            for (AiQualityCandidate candidate : candidateRepository.findBySampleId(stale.getId())) {
                if (AiQualityCandidate.STATUS_CANDIDATE.equals(candidate.getStatus())) {
                    candidateRepository.deleteById(candidate.getId());
                    log.info("清掉基于「无初稿」派生且未处理的候选 {}", candidate.getId());
                }
            }
            log.info("清掉「手搭」错误样本 pageId={}（现在能识别出 AI 初稿）", pageId);
        } catch (RuntimeException e) {
            log.debug("清理旧手搭样本失败 pageId={}: {}", pageId, e.getMessage());
        }
    }

    /** 真手搭页面：落一条只有最终版事实的样本 */
    private AiGenSample saveManualSample(String pageId, String prompt, Long moduleId) {
        JsonNode schema = pageSchemaClient.fetch(pageId);
        if (schema == null) {
            return null;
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
        // 这时只能派生正向断言（有什么），派生不出 negative —— 这是逻辑决定的。
        sample.setAiFactsJson(null);
        sample.setFinalFactsJson(write(finalFacts.toMap()));
        sample.setDiffJson(null);
        sample.setMagnitude(0);
        sample.setDiffSummary("手搭页面，无 AI 初稿可比");
        sample.setAiSchemaPageId(null);
        sample.setAiElementCount(0);
        sample.setFinalElementCount(countElements(schema));
        sample.setPairingOk(true);
        sample.setPairingNote(null);
        sample.setSource(AiGenSample.SOURCE_MANUAL);
        sample.setStatus(AiGenSample.STATUS_OBSERVED);
        sample.setUpdatedAt(now);
        save(sample);
        return sample;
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
