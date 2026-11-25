package com.free.ai.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.free.ai.model.document.AiEvalBaseline;
import com.free.ai.repository.AiEvalBaselineRepository;
import com.free.ai.service.EvalBaselineService;
import com.free.ai.service.EvalCaseService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 评测结构基线实现。
 * <p>
 * 「最近一次」按 {@code createdAt} 倒序取，而不是按 {@code generatedAt} 字符串排序 ——
 * 后者是脚本给的自由格式时间串，用它排序在格式不一致时会错。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EvalBaselineServiceImpl implements EvalBaselineService {

    private final AiEvalBaselineRepository repository;
    private final EvalCaseService evalCaseService;
    private final ObjectMapper objectMapper;

    @Override
    public Map<String, Object> save(String runId, String caseSetVersion, String generatedAt,
                                    JsonNode schemas, Integer expectedCaseCount,
                                    boolean allowPartial, String username) {
        if (!StringUtils.hasText(runId)) {
            throw new IllegalArgumentException("runId 不能为空");
        }
        if (schemas == null || !schemas.isObject() || schemas.isEmpty()) {
            throw new IllegalArgumentException("schemas 必须是非空对象");
        }
        Integer wholeCaseCount = activeCaseCount(caseSetVersion);
        boolean wholeRun = isWholeRun(expectedCaseCount, wholeCaseCount);

        AiEvalBaseline baseline = repository.findByRunId(runId).orElseGet(AiEvalBaseline::new);
        boolean created = baseline.getId() == null;

        // 子集运行：**合并**而不是替换。
        // 早期是「拒绝保存」（assertCoversWholeCaseSet），但拒绝只防住了误用，
        // 没解决"用 --only 调试后基线就坏了"这件事 —— 调试跑本身是合法需求。
        // 合并之后：跑一条就只更新那一条，其余用例的比对基准原样保留。
        JsonNode effective = schemas;
        String mergedFrom = null;
        if (!wholeRun) {
            AiEvalBaseline previous = latestOtherThan(runId);
            if (previous != null) {
                mergedFrom = previous.getRunId();
                effective = merge(previous.getSchemasJson(), schemas);
            }
        }

        baseline.setRunId(runId);
        baseline.setCaseSetVersion(caseSetVersion);
        baseline.setGeneratedAt(generatedAt);
        baseline.setSchemasJson(write(effective));
        baseline.setCaseCount(effective.size());
        baseline.setMergedFromRunId(mergedFrom);
        baseline.setSavedBy(username);
        if (created) {
            baseline.setCreatedAt(LocalDateTime.now());
        }
        repository.save(baseline);
        log.info("结构基线已保存 runId={} cases={} version={} by={} whole={} mergedFrom={}",
                runId, effective.size(), caseSetVersion, username, wholeRun, mergedFrom);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("runId", runId);
        result.put("caseCount", effective.size());
        // thisRunCaseCount 与 caseCount 分开：前者是"本次跑了几条"，
        // 后者是"这份基线覆盖几条"。子集跑时两者不同，页面要能看出差别。
        result.put("thisRunCaseCount", schemas.size());
        result.put("wholeRun", wholeRun);
        result.put("wholeCaseCount", wholeCaseCount);
        result.put("mergedFromRunId", mergedFrom);
        result.put("created", created);
        return result;
    }

    /**
     * 本次运行是否覆盖整集。
     * <p>
     * 判据是**本次运行的用例数**（{@code expectedCaseCount}）与生效用例集条数的比较，
     * 而不是「成功产出几条 schema」—— 全量跑时某条用例模型报错、拿不到结构，
     * 那仍然是全量运行，应当允许覆盖（其余用例照样可作参照）。
     * <p>
     * {@code expectedCaseCount} 为 null、或库里读不到总条数时，按全量处理：
     * 信息不足时**不猜子集**，否则会把一次正常全量跑误判成合并。
     */
    private boolean isWholeRun(Integer expectedCaseCount, Integer wholeCaseCount) {
        if (expectedCaseCount == null || wholeCaseCount == null || wholeCaseCount <= 0) {
            return true;
        }
        return expectedCaseCount >= wholeCaseCount;
    }

    /** 上一个基线（按 createdAt 倒序，排除当前 runId） */
    private AiEvalBaseline latestOtherThan(String excludeRunId) {
        try {
            for (AiEvalBaseline item : repository.findAll(Sort.by(Sort.Direction.DESC, "createdAt"))) {
                if (!excludeRunId.equals(item.getRunId())) {
                    return item;
                }
            }
            return null;
        } catch (RuntimeException e) {
            log.warn("读取上一份基线失败，本次按不合并处理: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 按 caseId 合并：{@code previous} 为底，{@code incoming} 覆盖同名键。
     * <p>
     * 解析失败时退回 {@code incoming}：宁可少几条历史，也不能因为一份坏基线整次保存失败。
     */
    private JsonNode merge(String previousJson, JsonNode incoming) {
        ObjectNode merged;
        JsonNode previous = parse(previousJson);
        if (previous != null && previous.isObject()) {
            merged = previous.deepCopy();
        } else {
            merged = objectMapper.createObjectNode();
        }
        incoming.fields().forEachRemaining(entry -> merged.set(entry.getKey(), entry.getValue()));
        return merged;
    }

    /** 生效用例集的条数；查不到返回 null */
    private Integer activeCaseCount(String caseSetVersion) {
        try {
            if (StringUtils.hasText(caseSetVersion)) {
                Map<String, Object> view = evalCaseService.byVersionView(caseSetVersion);
                if (view != null && view.get("samples") instanceof JsonNode samples) {
                    return samples.size();
                }
            }
            Map<String, Object> active = evalCaseService.activeSetView();
            if (active != null && active.get("samples") instanceof JsonNode samples) {
                return samples.size();
            }
        } catch (RuntimeException e) {
            log.warn("读取用例集条数失败，跳过全集校验: {}", e.getMessage());
        }
        return null;
    }

    @Override
    public Map<String, Object> latest(String excludeRunId) {
        try {
            List<AiEvalBaseline> all = repository.findAll(
                    Sort.by(Sort.Direction.DESC, "createdAt"));
            for (AiEvalBaseline baseline : all) {
                if (StringUtils.hasText(excludeRunId) && excludeRunId.equals(baseline.getRunId())) {
                    continue;
                }
                return view(baseline, true);
            }
            return null;
        } catch (RuntimeException e) {
            log.warn("读取结构基线失败: {}", e.getMessage());
            return null;
        }
    }

    @Override
    public List<Map<String, Object>> versions() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (AiEvalBaseline baseline : repository.findAllByOrderByCreatedAtDesc()) {
            rows.add(view(baseline, false));
        }
        return rows;
    }

    @Override
    public Map<String, Object> byRunId(String runId) {
        if (!StringUtils.hasText(runId)) {
            return null;
        }
        return repository.findByRunId(runId).map(item -> view(item, true)).orElse(null);
    }

    private Map<String, Object> view(AiEvalBaseline baseline, boolean withSchemas) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("runId", baseline.getRunId());
        view.put("caseSetVersion", baseline.getCaseSetVersion());
        view.put("generatedAt", baseline.getGeneratedAt());
        view.put("caseCount", baseline.getCaseCount());
        view.put("savedBy", baseline.getSavedBy());
        view.put("createdAt", baseline.getCreatedAt());
        if (withSchemas) {
            view.put("schemas", parse(baseline.getSchemasJson()));
        }
        return view;
    }

    private String write(JsonNode node) {
        try {
            return objectMapper.writeValueAsString(node);
        } catch (Exception e) {
            throw new IllegalArgumentException("序列化失败: " + e.getMessage());
        }
    }

    private JsonNode parse(String json) {
        if (!StringUtils.hasText(json)) {
            return null;
        }
        try {
            return objectMapper.readTree(json);
        } catch (Exception e) {
            log.warn("结构基线解析失败: {}", e.getMessage());
            return null;
        }
    }
}
