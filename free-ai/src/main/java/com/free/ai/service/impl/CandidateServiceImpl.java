package com.free.ai.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.free.ai.client.eval.EvalRemoteClient;
import com.free.ai.model.document.AiGenSample;
import com.free.ai.model.document.AiQualityCandidate;
import com.free.ai.repository.AiGenSampleRepository;
import com.free.ai.repository.AiQualityCandidateRepository;
import com.free.ai.service.CandidateService;
import com.free.ai.support.AiJson;
import com.free.common.schema.ComponentGroups;
import com.free.common.schema.ExpectDeriver;
import com.free.common.schema.SchemaDiff;
import com.free.common.schema.SchemaFacts;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 候选题实现。
 * <p>
 * 三条纪律：
 * <ol>
 *   <li><b>只读真实流量</b>：评测跑出来的样本不能当考题来源（那是拿题库喂题库）。</li>
 *   <li><b>同一需求只出一条</b>：同一个人反复调同一个页面会产生多条样本，
 *       按 {@code promptHash} 去重，取改动最多的那条。</li>
 *   <li><b>不自动 accept</b>：派生结果必然带着"那个人"的个人偏好
 *       （他要 5 列表格，别人可能只要 3 列），机器不该替团队决定考什么。</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CandidateServiceImpl implements CandidateService {

    private final AiGenSampleRepository sampleRepository;
    private final AiQualityCandidateRepository candidateRepository;
    private final EvalRemoteClient evalRemoteClient;
    private final AiJson aiJson;
    private final ObjectMapper objectMapper;

    // ------------------------------------------------------------------ 生成

    @Override
    public Map<String, Object> deriveFromSample(String sampleId) {
        if (!StringUtils.hasText(sampleId)) {
            return null;
        }
        AiGenSample sample = sampleRepository.findById(sampleId).orElse(null);
        if (sample == null) {
            return null;
        }
        // ---- 判重按**页面**，不按题面文字
        //
        // 原来只看 promptHash，于是「同一页面 + 改一下题面措辞」就生成第二条候选、
        // 又能进题库一次 —— 题库里同一页面出现两道题，评测重复消耗，通过率还被重复计入。
        //
        // 一个页面最多一道题的依据：一道题就是 (题面, 断言) 一个整体，
        // 同一页面的两次登记实质是同一道题的不同措辞版本，不是两道题。
        AiQualityCandidate existing = findCandidateOfPage(sample.getPageId(), sample.getId());
        if (existing != null) {
            String status = existing.getStatus();
            // 已进题库：**明确拒绝**，不静默返回旧的
            // （静默返回会让人以为"重新登记换成新的了"，实际上题库里那道题一动没动）
            if (AiQualityCandidate.STATUS_ACCEPTED.equals(status)) {
                Map<String, Object> blocked = view(existing);
                blocked.put("blocked", "already_in_library");
                blocked.put("blockedReason", "这个页面已经是一道题了（"
                        + existing.getId() + " → caseId=" + existing.getCaseId()
                        + "）。要改这道题，请去题库编辑它；要换掉它，先从题库删除再重新登记。");
                return blocked;
            }
            // 已拒绝：允许重新派生（人可能改了主意，或换了个题面）
            if (AiQualityCandidate.STATUS_REJECTED.equals(status)) {
                try {
                    refreshDerived(existing, sample);
                    existing.setStatus(AiQualityCandidate.STATUS_CANDIDATE);
                    existing.setRejectReason(null);
                    existing.setDecidedAt(null);
                    existing.setDecidedBy(null);
                    candidateRepository.save(existing);
                    log.info("候选 {} 曾被拒绝，按当前规则重新派生并恢复为待审", existing.getId());
                } catch (RuntimeException e) {
                    log.warn("候选 {} 重新派生失败: {}", existing.getId(), e.getMessage());
                }
                return view(existing);
            }
            // 待审：按当前规则重新派生并更新
            //
            // 为什么必须重新派生：派生规则会随版本改进（比如新支持「人删了指标卡 →
            // 派生 maxDataCards」）。直接返回旧的会让规则改进对存量永远不生效，
            // 而且人重新登记一次看到的还是旧断言、没有任何提示。
            // 实测踩到：修好 maxDataCards 后重新登记，候选里依然没有这个键。
            try {
                refreshDerived(existing, sample);
                candidateRepository.save(existing);
                log.info("候选 {} 已按当前规则重新派生", existing.getId());
            } catch (RuntimeException e) {
                log.warn("候选 {} 重新派生失败，保留旧内容: {}",
                        existing.getId(), e.getMessage());
            }
            return view(existing);
        }
        if (!sample.isPairingOk()) {
            // 配对不可信时 diff 不代表"人改了什么"，而手工登记本来就没有 diff，
            // 所以只拦"配错了对"的那种，不拦手工样本。
            return null;
        }
        try {
            AiQualityCandidate candidate = deriveCandidate(sample);
            candidateRepository.save(candidate);
            sample.setStatus(AiGenSample.STATUS_CANDIDATE);
            sample.setCandidateId(candidate.getId());
            sample.setUpdatedAt(LocalDateTime.now());
            sampleRepository.save(sample);
            log.info("已从样本 {} 立即派生候选 {}", sampleId, candidate.getId());
            return view(candidate);
        } catch (RuntimeException e) {
            log.warn("从样本 {} 派生候选失败: {}", sampleId, e.getMessage());
            return null;
        }
    }

    /**
     * 找这个页面已有的候选。
     * <p>
     * 优先按 {@code pageId} 精确查；查不到时退回按 {@code sampleId} 查
     * （历史数据的 pageId 字段是空的，靠样本能补上）。
     * <p>
     * 也顺带按 promptHash 兜一次：万一同一页面有两条历史候选，
     * 至少不会因为找不到而再插第三条。
     */
    private AiQualityCandidate findCandidateOfPage(String pageId, String sampleId) {
        try {
            if (StringUtils.hasText(pageId)) {
                List<AiQualityCandidate> rows =
                        candidateRepository.findByPageIdOrderByCreatedAtDesc(pageId);
                if (!rows.isEmpty()) {
                    // 有已进题库的优先返回它（那是"不能重复登记"的依据）
                    for (AiQualityCandidate row : rows) {
                        if (AiQualityCandidate.STATUS_ACCEPTED.equals(row.getStatus())) {
                            return row;
                        }
                    }
                    return rows.get(0);
                }
            }
            if (StringUtils.hasText(sampleId)) {
                List<AiQualityCandidate> bySample = candidateRepository.findBySampleId(sampleId);
                if (!bySample.isEmpty()) {
                    return bySample.get(0);
                }
            }
        } catch (RuntimeException e) {
            log.debug("按页面查候选失败 pageId={}: {}", pageId, e.getMessage());
        }
        return null;
    }

    /**
     * 用当前规则重算一条已存在候选的派生字段。
     * <p>
     * 只改**机器派生**的字段（expect / notes / needsConfirm / gaps / diff 摘要 /
     * 类型对比 / magnitude）。不碰 status、id、sampleId、caseId、decidedBy ——
     * 那些是人的决定或身份，重算规则不该动它们。
     */
    private void refreshDerived(AiQualityCandidate target, AiGenSample sample) {
        SchemaFacts finalFacts = readFacts(sample.getFinalFactsJson());
        SchemaFacts aiFacts = readFacts(sample.getAiFactsJson());
        SchemaDiff diff = readDiff(sample.getDiffJson());
        ExpectDeriver.Derived derived = ExpectDeriver.derive(finalFacts, diff);
        // 顺手补齐 pageId / sampleId：历史数据这两个字段可能是空的，
        // 不补的话下次判重仍然只能退回 promptHash（等于没修）
        if (StringUtils.hasText(sample.getPageId())) {
            target.setPageId(sample.getPageId());
        }
        if (StringUtils.hasText(sample.getId())) {
            target.setSampleId(sample.getId());
        }

        target.setDerivedExpectJson(write(derived.expect()));
        target.setDerivedNotesJson(write(derived.notes()));
        target.setNeedsConfirmJson(write(derived.needsConfirm()));
        target.setGapsJson(write(derived.gaps()));
        target.setDiffSummary(sample.getDiffSummary());
        target.setMagnitude(sample.getMagnitude());
        target.setAiTypesJson(write(sortedTypes(aiFacts)));
        target.setFinalTypesJson(write(sortedTypes(finalFacts)));
        // 题面可能也变了（人重新登记时改了措辞）
        if (StringUtils.hasText(sample.getPrompt())) {
            target.setPrompt(sample.getPrompt());
            target.setName(nameOf(sample.getPrompt()));
        }
    }

    @Override
    public Map<String, Object> generate(int days, int limit, boolean requireEdited) {
        int window = Math.max(1, Math.min(days <= 0 ? 30 : days, 180));
        int cap = Math.max(1, Math.min(limit <= 0 ? 20 : limit, 100));
        LocalDateTime since = LocalDateTime.now().minusDays(window);

        List<AiGenSample> samples = sampleRepository
                .findTop1000ByCreatedAtAfterOrderByCreatedAtDesc(since);
        int scanned = 0;
        int created = 0;
        int skippedDuplicate = 0;
        int skippedNoPrompt = 0;
        int skippedEval = 0;
        int skippedBadPairing = 0;

        // 同一 promptHash 只保留改动规模最大的一条：
        // 人反复调同一个页面会产生多条样本，但那是同一道题
        Map<String, AiGenSample> bestByPrompt = new LinkedHashMap<>();
        for (AiGenSample sample : samples) {
            scanned++;
            if (AiGenSample.SOURCE_EVAL.equals(sample.getSource())) {
                // 评测样本不能当考题来源：那是拿现有题库喂题库，只会造出重复题
                skippedEval++;
                continue;
            }
            if (!sample.isPairingOk()) {
                // 配对不可信 → diff 不代表"人改了什么" → 派生出的题是垃圾。
                // 而且垃圾题比没有题更糟：它会训练出错误的判定。
                skippedBadPairing++;
                continue;
            }
            if (!StringUtils.hasText(sample.getPrompt())
                    || !StringUtils.hasText(sample.getPromptHash())) {
                skippedNoPrompt++;
                continue;
            }
            if (requireEdited && sample.getMagnitude() <= 0) {
                continue;
            }
            AiGenSample current = bestByPrompt.get(sample.getPromptHash());
            if (current == null || sample.getMagnitude() > current.getMagnitude()) {
                bestByPrompt.put(sample.getPromptHash(), sample);
            }
        }

        for (AiGenSample sample : bestByPrompt.values()) {
            if (created >= cap) {
                break;
            }
            // 已有候选（任何状态）就跳过：同一条被拒过也不该反复冒出来
            if (candidateRepository.findByPromptHash(sample.getPromptHash()).isPresent()) {
                skippedDuplicate++;
                continue;
            }
            try {
                AiQualityCandidate candidate = deriveCandidate(sample);
                candidateRepository.save(candidate);
                sample.setStatus(AiGenSample.STATUS_CANDIDATE);
                sample.setCandidateId(candidate.getId());
                sample.setUpdatedAt(LocalDateTime.now());
                sampleRepository.save(sample);
                created++;
            } catch (RuntimeException e) {
                log.warn("派生候选失败 sampleId={}: {}", sample.getId(), e.getMessage());
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("windowDays", window);
        result.put("scanned", scanned);
        result.put("created", created);
        result.put("skippedDuplicate", skippedDuplicate);
        result.put("skippedNoPrompt", skippedNoPrompt);
        result.put("skippedEval", skippedEval);
        result.put("skippedBadPairing", skippedBadPairing);
        return result;
    }

    /** 一条样本 → 一条候选（纯确定性，不含 LLM） */
    private AiQualityCandidate deriveCandidate(AiGenSample sample) {
        SchemaFacts finalFacts = readFacts(sample.getFinalFactsJson());
        SchemaFacts aiFacts = readFacts(sample.getAiFactsJson());
        SchemaDiff diff = readDiff(sample.getDiffJson());

        ExpectDeriver.Derived derived = ExpectDeriver.derive(finalFacts, diff);

        AiQualityCandidate candidate = new AiQualityCandidate();
        candidate.setSampleId(sample.getId());
        // pageId 必须落库：它是「一个页面最多一道题」的判重依据，
        // 靠 sampleId 反查会在样本被清理后失效（实测 4 条候选全部悬空）
        candidate.setPageId(sample.getPageId());
        candidate.setPromptHash(sample.getPromptHash());
        candidate.setPrompt(sample.getPrompt());
        candidate.setScene(sample.getScene());
        candidate.setModuleId(sample.getModuleId());
        candidate.setName(nameOf(sample.getPrompt()));
        candidate.setCategory(categoryOf(sample.getScene()));
        candidate.setDerivedExpectJson(write(derived.expect()));
        candidate.setDerivedNotesJson(write(derived.notes()));
        candidate.setNeedsConfirmJson(write(derived.needsConfirm()));
        candidate.setGapsJson(write(derived.gaps()));
        candidate.setDiffSummary(sample.getDiffSummary());
        candidate.setMagnitude(sample.getMagnitude());
        // 页面上给人看"AI 给了什么 vs 人最终要什么"
        candidate.setAiTypesJson(write(sortedTypes(aiFacts)));
        candidate.setFinalTypesJson(write(sortedTypes(finalFacts)));
        candidate.setStatus(AiQualityCandidate.STATUS_CANDIDATE);
        candidate.setCreatedAt(LocalDateTime.now());
        return candidate;
    }

    // ------------------------------------------------------------------ 审核

    @Override
    public List<Map<String, Object>> list(String status) {
        List<AiQualityCandidate> rows = StringUtils.hasText(status)
                ? candidateRepository.findByStatusOrderByMagnitudeDesc(status)
                : candidateRepository.findAllByOrderByCreatedAtDesc();
        List<Map<String, Object>> result = new ArrayList<>();
        for (AiQualityCandidate row : rows) {
            result.add(view(row));
        }
        return result;
    }

    @Override
    public Map<String, Object> detail(String id) {
        return candidateRepository.findById(id).map(this::view).orElse(null);
    }

    @Override
    public Map<String, Object> accept(String id, Map<String, Object> overrides, String username) {
        AiQualityCandidate candidate = candidateRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("候选不存在: " + id));
        if (!AiQualityCandidate.STATUS_CANDIDATE.equals(candidate.getStatus())) {
            throw new IllegalStateException("候选已处理（" + candidate.getStatus() + "），不能重复接受");
        }
        String version = evalRemoteClient.activeCaseSetVersion();
        // 允许人指定目标版本：默认落当前生效版，但也可以先建好 v2 往里攒题、
        // 攒够了再切 —— 否则「想给下一版加题」就必须先把 v2 设为生效，
        // 那会让一版空题库短暂变成评测的参照系。
        String requested = text(overrides, "setVersion", null);
        if (StringUtils.hasText(requested)) {
            version = requested;
        }
        if (!StringUtils.hasText(version)) {
            throw new IllegalStateException(
                    "当前没有生效题库版本：先在评测页建一版（POST /api/ai/eval/cases/sets），"
                            + "或在 accept 时用 setVersion 指定目标版本");
        }

        ObjectNode expect = readObject(candidate.getDerivedExpectJson());
        ObjectNode notes = readObject(candidate.getDerivedNotesJson());
        applyOverrides(expect, notes, overrides);

        Map<String, Object> sample = new LinkedHashMap<>();
        sample.put("name", text(overrides, "name", candidate.getName()));
        sample.put("category", text(overrides, "category", candidate.getCategory()));
        sample.put("scene", candidate.getScene());
        if (candidate.getModuleId() != null) {
            sample.put("moduleId", candidate.getModuleId());
        }
        sample.put("prompt", text(overrides, "prompt", candidate.getPrompt()));
        sample.put("expect", aiJson.mapper().convertValue(expect, Map.class));
        sample.put("expectNotes", aiJson.mapper().convertValue(notes, Map.class));
        sample.put("source", "sample");
        Map<String, Object> provenance = new LinkedHashMap<>();
        provenance.put("sampleId", candidate.getSampleId());
        provenance.put("candidateId", candidate.getId());
        sample.put("provenance", provenance);

        JsonNode saved = evalRemoteClient.saveCase(version, sample);
        if (saved == null) {
            throw new IllegalStateException(
                    "写进题库失败：free-eval 不可达或返回非 0（候选保持未处理，可重试）");
        }

        candidate.setStatus(AiQualityCandidate.STATUS_ACCEPTED);
        candidate.setCaseId(saved.path("id").asText(null));
        candidate.setDecidedAt(LocalDateTime.now());
        candidate.setDecidedBy(username);
        candidateRepository.save(candidate);

        // 样本也跟着标 accepted：一条样本只该被用一次
        sampleRepository.findById(candidate.getSampleId()).ifPresent(item -> {
            item.setStatus(AiGenSample.STATUS_ACCEPTED);
            item.setUpdatedAt(LocalDateTime.now());
            sampleRepository.save(item);
        });

        log.info("候选已进题库 candidate={} case={} version={} by={}",
                id, candidate.getCaseId(), version, username);
        Map<String, Object> result = view(candidate);
        result.put("caseId", candidate.getCaseId());
        result.put("setVersion", version);
        return result;
    }

    @Override
    public Map<String, Object> reject(String id, String reason, String username) {
        AiQualityCandidate candidate = candidateRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("候选不存在: " + id));
        if (!AiQualityCandidate.STATUS_CANDIDATE.equals(candidate.getStatus())) {
            throw new IllegalStateException("候选已处理（" + candidate.getStatus() + "）");
        }
        candidate.setStatus(AiQualityCandidate.STATUS_REJECTED);
        candidate.setRejectReason(StringUtils.hasText(reason) ? reason : "manual");
        candidate.setDecidedAt(LocalDateTime.now());
        candidate.setDecidedBy(username);
        candidateRepository.save(candidate);

        sampleRepository.findById(candidate.getSampleId()).ifPresent(item -> {
            item.setStatus(AiGenSample.STATUS_REJECTED);
            item.setUpdatedAt(LocalDateTime.now());
            sampleRepository.save(item);
        });
        log.info("候选被拒 candidate={} reason={} by={}", id, reason, username);
        return view(candidate);
    }

    @Override
    public int unlinkCase(String caseId) {
        if (!StringUtils.hasText(caseId)) {
            return 0;
        }
        int changed = 0;
        try {
            // 只能扫：caseId 不是索引字段，且一个 caseId 理论上只对应一条候选。
            // 数据量是个位数到几十，全表扫的成本可忽略。
            for (AiQualityCandidate candidate : candidateRepository.findAll()) {
                if (!caseId.equals(candidate.getCaseId())) {
                    continue;
                }
                candidate.setCaseId(null);
                // 退回待审：题目没了，这条候选回到"等人决定"的状态。
                // 用 rejected 是错的 —— 它没被拒绝，只是题被删了。
                candidate.setStatus(AiQualityCandidate.STATUS_CANDIDATE);
                candidate.setDecidedAt(null);
                candidate.setDecidedBy(null);
                candidateRepository.save(candidate);
                // 样本状态也要跟着退回：否则样本列表显示"已接受"，
                // 而它对应的题目已经被删了 —— 两处说法不一致，人无从判断。
                if (StringUtils.hasText(candidate.getSampleId())) {
                    sampleRepository.findById(candidate.getSampleId()).ifPresent(s -> {
                        s.setStatus(AiGenSample.STATUS_CANDIDATE);
                        s.setUpdatedAt(LocalDateTime.now());
                        sampleRepository.save(s);
                    });
                }
                changed++;
                log.info("题目 {} 已删除，候选 {} 退回待审（页面重新可登记）",
                        caseId, candidate.getId());
            }
        } catch (RuntimeException e) {
            log.warn("解除候选与题目的绑定失败 caseId={}: {}", caseId, e.getMessage());
        }
        return changed;
    }

    @Override
    public Map<String, Object> reset(String id, String username) {
        AiQualityCandidate candidate = candidateRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("候选不存在: " + id));
        if (!AiQualityCandidate.STATUS_ACCEPTED.equals(candidate.getStatus())) {
            // 没进过题库就没什么可解的：既不是错误也不需要动作
            Map<String, Object> noop = view(candidate);
            noop.put("reset", false);
            noop.put("note", "候选当前是 " + candidate.getStatus() + "，没有需要解除的题库绑定");
            return noop;
        }
        String caseId = candidate.getCaseId();
        // 先确认那道题**真的**不在了。只看 caseId 非空没有意义：
        // 它只说明"曾经进过题库"，而删题是另一个服务做的，回调可能失败。
        Boolean exists = evalRemoteClient.caseExists(caseId);
        if (exists == null) {
            throw new IllegalStateException(
                    "无法确认题目 " + caseId + " 是否还在题库（评测服务不可达），"
                            + "为避免同一页面出现两道题，本次未解除。请稍后重试");
        }
        if (Boolean.TRUE.equals(exists)) {
            throw new IllegalStateException(
                    "题目 " + caseId + " 还在题库里，不能解除 —— "
                            + "解除后这个页面能再收一道题，同一页面就会有两道。"
                            + "要换掉它请先在题库删除该题，再回来解除");
        }
        candidate.setCaseId(null);
        candidate.setStatus(AiQualityCandidate.STATUS_CANDIDATE);
        candidate.setDecidedAt(null);
        candidate.setDecidedBy(null);
        candidateRepository.save(candidate);
        if (StringUtils.hasText(candidate.getSampleId())) {
            sampleRepository.findById(candidate.getSampleId()).ifPresent(s -> {
                s.setStatus(AiGenSample.STATUS_CANDIDATE);
                s.setUpdatedAt(LocalDateTime.now());
                sampleRepository.save(s);
            });
        }
        log.info("候选 {} 已手动解除题库绑定（原 caseId={}，题目已不存在）by={}",
                id, caseId, username);

        Map<String, Object> result = view(candidate);
        result.put("reset", true);
        result.put("previousCaseId", caseId);
        result.put("note", "已解除，这个页面现在可以重新登记为考题");
        return result;
    }

    @Override
    public Map<String, Object> stats() {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            Map<String, Object> counts = new LinkedHashMap<>();
            for (String status : List.of(AiQualityCandidate.STATUS_CANDIDATE,
                    AiQualityCandidate.STATUS_ACCEPTED, AiQualityCandidate.STATUS_REJECTED)) {
                counts.put(status, candidateRepository.countByStatus(status));
            }
            result.put("counts", counts);
            result.put("total", candidateRepository.count());
        } catch (RuntimeException e) {
            result.put("available", false);
            result.put("reason", e.getMessage());
        }
        return result;
    }

    // ------------------------------------------------------------------ 内部

    /**
     * 人对派生结果的修改。
     * <p>
     * 支持三种改法：整份替换 {@code expect}、删掉某些键 {@code removeKeys}、
     * 以及常见字段的直接覆盖。派生只是初稿 —— 人可以改严（比如把观测到的 3 列改成 4 列）
     * 也可以改松（删掉他不认可的那条）。
     */
    @SuppressWarnings("unchecked")
    private void applyOverrides(ObjectNode expect, ObjectNode notes, Map<String, Object> overrides) {
        if (overrides == null) {
            return;
        }
        Object remove = overrides.get("removeKeys");
        if (remove instanceof List<?> list) {
            for (Object key : list) {
                if (key != null) {
                    expect.remove(String.valueOf(key));
                    notes.remove(String.valueOf(key));
                }
            }
        }
        Object merged = overrides.get("expect");
        if (merged instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() == null) {
                    continue;
                }
                expect.set(String.valueOf(entry.getKey()),
                        aiJson.mapper().valueToTree(entry.getValue()));
            }
        }
        Object mergedNotes = overrides.get("expectNotes");
        if (mergedNotes instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    notes.put(String.valueOf(entry.getKey()), String.valueOf(entry.getValue()));
                }
            }
        }
    }

    private SchemaFacts readFacts(String json) {
        if (!StringUtils.hasText(json)) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            @SuppressWarnings("unchecked")
            Map<String, Object> map = objectMapper.convertValue(node, Map.class);
            return SchemaFacts.fromMap(map);
        } catch (RuntimeException | java.io.IOException e) {
            log.debug("facts 解析失败: {}", e.getMessage());
            return null;
        }
    }

    private SchemaDiff readDiff(String json) {
        if (!StringUtils.hasText(json)) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            return new SchemaDiff(
                    texts(node, "typesRemoved"), texts(node, "typesAdded"),
                    texts(node, "seriesRemoved"), texts(node, "seriesAdded"),
                    texts(node, "apisRemoved"), texts(node, "apisAdded"),
                    texts(node, "dictsRemoved"), texts(node, "dictsAdded"),
                    texts(node, "varsRemoved"), texts(node, "varsAdded"),
                    texts(node, "dataSourcesRemoved"), texts(node, "dataSourcesAdded"),
                    texts(node, "childPairsRemoved"), texts(node, "childPairsAdded"),
                    node.path("columnDelta").asInt(0),
                    node.path("dataCardDelta").asInt(0),
                    node.path("chartGridDelta").asInt(0),
                    node.path("magnitude").asInt(0));
        } catch (RuntimeException | java.io.IOException e) {
            log.debug("diff 解析失败: {}", e.getMessage());
            return null;
        }
    }

    private static List<String> texts(JsonNode node, String field) {
        List<String> result = new ArrayList<>();
        JsonNode array = node.path(field);
        if (array.isArray()) {
            array.forEach(item -> {
                String text = item.asText("");
                if (!text.isBlank()) {
                    result.add(text);
                }
            });
        }
        return result;
    }

    /** 组件列表，按"先等价组、后单例"排序，页面上好读 */
    private List<String> sortedTypes(SchemaFacts facts) {
        if (facts == null) {
            return List.of();
        }
        List<String> grouped = new ArrayList<>();
        List<String> singles = new ArrayList<>();
        for (String type : facts.types()) {
            if (ComponentGroups.isGrouped(type)) {
                grouped.add(type);
            } else {
                singles.add(type);
            }
        }
        List<String> all = new ArrayList<>(grouped);
        all.addAll(singles);
        return all;
    }

    private static String nameOf(String prompt) {
        if (!StringUtils.hasText(prompt)) {
            return "未命名";
        }
        String single = prompt.replaceAll("\\s+", " ").trim();
        return single.length() > 30 ? single.substring(0, 30) : single;
    }

    private static String categoryOf(String scene) {
        if (!StringUtils.hasText(scene)) {
            return "未分类";
        }
        return switch (scene) {
            case "page_generate" -> "整页生成";
            case "page_modify" -> "页面修改";
            case "page_generate_from_plan" -> "按规划生成";
            default -> scene;
        };
    }

    private String write(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("JSON 序列化失败", e);
        }
    }

    private ObjectNode readObject(String json) {
        if (!StringUtils.hasText(json)) {
            return objectMapper.createObjectNode();
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            return node instanceof ObjectNode object ? object : objectMapper.createObjectNode();
        } catch (Exception e) {
            return objectMapper.createObjectNode();
        }
    }

    private static String text(Map<String, Object> map, String key, String fallback) {
        if (map == null) {
            return fallback;
        }
        Object value = map.get(key);
        if (value == null) {
            return fallback;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? fallback : text;
    }

    private Map<String, Object> view(AiQualityCandidate candidate) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", candidate.getId());
        row.put("sampleId", candidate.getSampleId());
        // pageId 必须回给前端：它是「一个页面最多一道题」的判重键，
        // 前端要靠它把「页面列表」和「已是题目的页面」做交集，提前标出不可登记的项。
        // sampleId 不可靠 —— 样本会被清理，实测曾有 4 条候选的 sampleId 全部悬空。
        row.put("pageId", candidate.getPageId());
        row.put("name", candidate.getName());
        row.put("category", candidate.getCategory());
        row.put("scene", candidate.getScene());
        row.put("moduleId", candidate.getModuleId());
        row.put("prompt", candidate.getPrompt());
        row.put("expect", parse(candidate.getDerivedExpectJson()));
        row.put("expectNotes", parse(candidate.getDerivedNotesJson()));
        row.put("needsConfirm", parse(candidate.getNeedsConfirmJson()));
        row.put("gaps", parse(candidate.getGapsJson()));
        row.put("diffSummary", candidate.getDiffSummary());
        row.put("magnitude", candidate.getMagnitude());
        row.put("aiTypes", parse(candidate.getAiTypesJson()));
        row.put("finalTypes", parse(candidate.getFinalTypesJson()));
        row.put("status", candidate.getStatus());
        row.put("rejectReason", candidate.getRejectReason());
        row.put("caseId", candidate.getCaseId());
        row.put("createdAt", candidate.getCreatedAt());
        row.put("decidedAt", candidate.getDecidedAt());
        row.put("decidedBy", candidate.getDecidedBy());
        return row;
    }

    private JsonNode parse(String json) {
        if (!StringUtils.hasText(json)) {
            return objectMapper.createObjectNode();
        }
        try {
            return objectMapper.readTree(json);
        } catch (Exception e) {
            return objectMapper.createObjectNode();
        }
    }
}
