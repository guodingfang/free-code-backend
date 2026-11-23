package com.free.ai.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
        assertCoversWholeCaseSet(caseSetVersion, expectedCaseCount, allowPartial);
        AiEvalBaseline baseline = repository.findByRunId(runId).orElseGet(AiEvalBaseline::new);
        boolean created = baseline.getId() == null;
        baseline.setRunId(runId);
        baseline.setCaseSetVersion(caseSetVersion);
        baseline.setGeneratedAt(generatedAt);
        baseline.setSchemasJson(write(schemas));
        baseline.setCaseCount(schemas.size());
        baseline.setSavedBy(username);
        if (created) {
            baseline.setCreatedAt(LocalDateTime.now());
        }
        repository.save(baseline);
        log.info("结构基线已保存 runId={} cases={} version={} by={}",
                runId, schemas.size(), caseSetVersion, username);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("runId", runId);
        result.put("caseCount", schemas.size());
        result.put("created", created);
        return result;
    }

    /**
     * 拒绝「子集运行」覆盖整体基线。
     * <p>
     * 判据是**本次运行的用例数**（{@code expectedCaseCount}）与生效用例集条数的比较，
     * 而不是「成功产出几条 schema」—— 全量跑时某条用例模型报错、拿不到结构，
     * 那仍然是全量运行，应当允许保存（其余用例照样可作参照）。
     * <p>
     * {@code expectedCaseCount} 为 null 时不校验（兼容老调用方）。
     */
    private void assertCoversWholeCaseSet(String caseSetVersion, Integer expectedCaseCount,
                                          boolean allowPartial) {
        if (expectedCaseCount == null || allowPartial) {
            return;
        }
        Integer total = activeCaseCount(caseSetVersion);
        if (total == null || total <= 0) {
            // 没有生效用例集时无从比较，放行（否则空库里连基线都建不了）
            return;
        }
        if (expectedCaseCount < total) {
            throw new IllegalArgumentException(
                    "本次只跑了 " + expectedCaseCount + " / " + total + " 条用例，不能覆盖整集基线"
                            + "（会导致其余 " + (total - expectedCaseCount) + " 条用例的漂移比对静默跳过）。"
                            + "跑全量，或显式传 allowPartial=true 保存子集基线");
        }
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
