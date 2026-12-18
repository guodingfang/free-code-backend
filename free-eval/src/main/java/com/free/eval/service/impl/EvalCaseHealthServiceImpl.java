package com.free.eval.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.eval.model.document.AiEvalCase;
import com.free.eval.model.document.AiEvalCaseResult;
import com.free.eval.model.document.AiEvalCaseSet;
import com.free.eval.repository.AiEvalCaseRepository;
import com.free.eval.repository.AiEvalCaseResultRepository;
import com.free.eval.repository.AiEvalCaseSetRepository;
import com.free.eval.service.EvalCaseHealthService;
import com.free.eval.support.CaseHealth;
import com.free.eval.support.EvalCaseNames;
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
 * 题库健康度实现。
 * <p>
 * 数据来源是 {@code ai_eval_case_results}（逐题一文档），不是 run 的大 JSON ——
 * 后者没法按题聚合。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EvalCaseHealthServiceImpl implements EvalCaseHealthService {

    private final AiEvalCaseResultRepository resultRepository;
    private final AiEvalCaseRepository caseRepository;
    private final AiEvalCaseSetRepository setRepository;
    private final ObjectMapper objectMapper;

    @Override
    public Map<String, Object> health(int days) {
        int window = Math.max(1, Math.min(days <= 0 ? 30 : days, 180));
        List<AiEvalCaseResult> results;
        try {
            results = resultRepository.findByCreatedAtAfter(LocalDateTime.now().minusDays(window));
        } catch (RuntimeException e) {
            log.warn("读取逐题结果失败: {}", e.getMessage());
            results = List.of();
        }

        List<Map<String, Object>> rows = new ArrayList<>();
        for (AiEvalCaseResult item : results) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("caseId", item.getCaseId());
            row.put("caseName", item.getCaseName());
            row.put("usable", item.isUsable());
            row.put("requirementTotal", item.getRequirementTotal());
            row.put("requirementPassed", item.getRequirementPassed());
            row.put("createdAt", item.getCreatedAt() == null
                    ? null : item.getCreatedAt().toString());
            rows.add(row);
        }
        List<CaseHealth.Stats> stats = new ArrayList<>(CaseHealth.aggregate(rows));

        // 从未跑过的题也要列出来（health 里没有它们的结果，但"从未跑过"本身就是问题）
        stats = mergeNeverRun(stats);

        List<Map<String, Object>> cases = new ArrayList<>();
        for (CaseHealth.Stats item : stats) {
            cases.add(item.toRow());
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("windowDays", window);
        result.put("summary", CaseHealth.summary(stats));
        result.put("cases", cases);
        return result;
    }

    /** 当前题库里存在、但窗口内一次都没跑过的题：补成 runs=0，verdict=stale */
    private List<CaseHealth.Stats> mergeNeverRun(List<CaseHealth.Stats> stats) {
        List<CaseHealth.Stats> merged = new ArrayList<>(stats);
        java.util.Set<String> seen = new java.util.HashSet<>();
        stats.forEach(item -> seen.add(item.caseId()));
        try {
            AiEvalCaseSet set = setRepository.findFirstByActiveTrueOrderByUpdatedAtDesc()
                    .orElse(null);
            if (set == null) {
                return merged;
            }
            for (AiEvalCase item : caseRepository.findBySetVersionAndStatusOrderByIdAsc(
                    set.getVersion(), AiEvalCase.STATUS_ACTIVE)) {
                if (!seen.contains(item.getId())) {
                    merged.add(new CaseHealth.Stats(item.getId(),
                            EvalCaseNames.of(item.getName(), item.getPrompt()),
                            0, 0, 0, 0, null));
                }
            }
        } catch (RuntimeException e) {
            log.debug("补充从未跑过的题失败: {}", e.getMessage());
        }
        return merged;
    }

    @Override
    public void recordRun(String runId, String setVersion,
                          List<Map<String, Object>> caseResults) {
        if (!StringUtils.hasText(runId) || caseResults == null || caseResults.isEmpty()) {
            return;
        }
        try {
            // 同一 runId 重复上报（任务重试）时先清掉旧的，避免通过率被重复计数
            resultRepository.deleteByRunId(runId);
            LocalDateTime now = LocalDateTime.now();
            List<AiEvalCaseResult> rows = new ArrayList<>();
            for (Map<String, Object> item : caseResults) {
                AiEvalCaseResult row = new AiEvalCaseResult();
                row.setRunId(runId);
                row.setSetVersion(setVersion);
                row.setCaseId(str(item.get("id")));
                row.setCaseName(str(item.get("name")));
                row.setUsable(Boolean.TRUE.equals(item.get("usable")));
                row.setPassed(Boolean.TRUE.equals(item.get("passed")));
                row.setSchemaValid(Boolean.TRUE.equals(item.get("schemaValid")));
                Map<String, Object> requirement = asMap(item.get("requirementChecks"));
                row.setRequirementTotal(intOf(requirement.get("total")));
                row.setRequirementPassed(intOf(requirement.get("passed")));
                row.setLatencyMs(intOf(item.get("latencyMs")));
                row.setRenderStatus(str(item.get("renderStatus")));
                row.setFailedJson(write(item.get("failed")));
                row.setFailedHardJson(write(item.get("failedHardChecks")));
                row.setObservationsJson(write(item.get("observations")));
                row.setChecksJson(write(item.get("checks")));
                row.setCreatedAt(now);
                rows.add(row);
            }
            resultRepository.saveAll(rows);
            log.info("逐题结果已落库 runId={} 条数={}", runId, rows.size());
        } catch (RuntimeException e) {
            // 落库失败不能让评测结果本身丢失：run 的汇总已在 ai_eval_runs 里
            log.warn("逐题结果落库失败 runId={}: {}", runId, e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    private static String str(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value);
        return text.isBlank() || "null".equals(text) ? null : text;
    }

    private static int intOf(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }

    private String write(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            return null;
        }
    }
}
