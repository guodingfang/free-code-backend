package com.free.ai.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.ai.model.document.AiEvalBaseline;
import com.free.ai.repository.AiEvalBaselineRepository;
import com.free.ai.service.EvalBaselineService;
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
    private final ObjectMapper objectMapper;

    @Override
    public Map<String, Object> save(String runId, String caseSetVersion, String generatedAt,
                                    JsonNode schemas, String username) {
        if (!StringUtils.hasText(runId)) {
            throw new IllegalArgumentException("runId 不能为空");
        }
        if (schemas == null || !schemas.isObject() || schemas.isEmpty()) {
            throw new IllegalArgumentException("schemas 必须是非空对象");
        }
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
