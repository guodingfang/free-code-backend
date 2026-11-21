package com.free.ai.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.ai.model.document.AiEvalCaseSet;
import com.free.ai.repository.AiEvalCaseSetRepository;
import com.free.ai.service.EvalCaseService;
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
 * 评测用例集实现。
 * <p>
 * 结构化 JSON 以字符串落库（Spring Data 不能直接映射 {@code ObjectNode}），
 * 这里负责写入时序列化、读出时反序列化 —— 对外仍返回结构化数据。
 * <p>
 * 「同一时刻只有一个生效版本」用手工维护而不是唯一索引：
 * 切换生效需要先把旧版置 false 再置新版 true，唯一索引会让中间态直接抛异常。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EvalCaseServiceImpl implements EvalCaseService {

    private final AiEvalCaseSetRepository repository;
    private final ObjectMapper objectMapper;

    @Override
    public Map<String, Object> activeSetView() {
        AiEvalCaseSet set;
        try {
            set = repository.findFirstByActiveTrueOrderByUpdatedAtDesc().orElse(null);
        } catch (RuntimeException e) {
            log.warn("读取生效用例集失败: {}", e.getMessage());
            return null;
        }
        if (set == null) {
            return null;
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("version", set.getVersion());
        view.put("purpose", set.getPurpose());
        view.put("active", Boolean.TRUE.equals(set.getActive()));
        view.put("sampleCount", set.getSampleCount());
        view.put("importedBy", set.getImportedBy());
        view.put("updatedAt", set.getUpdatedAt());
        view.put("environment", parse(set.getEnvironmentJson()));
        view.put("judging", parse(set.getJudgingJson()));
        view.put("knownGaps", parse(set.getKnownGapsJson()));
        view.put("samples", parse(set.getSamplesJson()));
        return view;
    }

    @Override
    public List<Map<String, Object>> versions() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (AiEvalCaseSet set : repository.findAllByOrderByCreatedAtDesc()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("version", set.getVersion());
            row.put("sampleCount", set.getSampleCount());
            row.put("active", Boolean.TRUE.equals(set.getActive()));
            row.put("importedBy", set.getImportedBy());
            row.put("createdAt", set.getCreatedAt());
            row.put("updatedAt", set.getUpdatedAt());
            rows.add(row);
        }
        return rows;
    }

    @Override
    public Map<String, Object> importSet(JsonNode body, String username, boolean activate) {
        if (body == null || !body.isObject()) {
            throw new IllegalArgumentException("body 必须是 JSON 对象");
        }
        String version = text(body, "version");
        if (!StringUtils.hasText(version)) {
            throw new IllegalArgumentException("version 不能为空");
        }
        JsonNode samples = body.get("samples");
        if (samples == null || !samples.isArray() || samples.isEmpty()) {
            throw new IllegalArgumentException("samples 必须是非空数组");
        }

        AiEvalCaseSet set = repository.findByVersion(version).orElseGet(AiEvalCaseSet::new);
        boolean created = set.getId() == null;
        set.setVersion(version);
        set.setPurpose(text(body, "purpose"));
        set.setEnvironmentJson(write(body.get("environment")));
        set.setJudgingJson(write(body.get("judging")));
        set.setKnownGapsJson(write(body.get("knownGaps")));
        set.setSamplesJson(write(samples));
        set.setSampleCount(samples.size());
        set.setImportedBy(username);
        set.setUpdatedAt(LocalDateTime.now());
        if (created) {
            set.setCreatedAt(LocalDateTime.now());
        }
        if (activate) {
            set.setActive(Boolean.TRUE);
        } else if (set.getActive() == null) {
            set.setActive(Boolean.FALSE);
        }
        repository.save(set);
        if (activate) {
            deactivateOthers(version);
        }
        log.info("用例集已导入 version={} samples={} activate={} by={}",
                version, samples.size(), activate, username);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("version", version);
        result.put("sampleCount", samples.size());
        result.put("active", Boolean.TRUE.equals(set.getActive()));
        result.put("created", created);
        return result;
    }

    @Override
    public Map<String, Object> activate(String version, String username) {
        AiEvalCaseSet set = repository.findByVersion(version)
                .orElseThrow(() -> new IllegalArgumentException("用例集版本不存在: " + version));
        set.setActive(Boolean.TRUE);
        set.setUpdatedAt(LocalDateTime.now());
        repository.save(set);
        deactivateOthers(version);
        log.info("用例集生效版本切换为 {} by={}", version, username);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("version", version);
        result.put("active", true);
        return result;
    }

    @Override
    public Map<String, Object> byVersionView(String version) {
        AiEvalCaseSet set = repository.findByVersion(version).orElse(null);
        if (set == null) {
            return null;
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("version", set.getVersion());
        view.put("purpose", set.getPurpose());
        view.put("active", Boolean.TRUE.equals(set.getActive()));
        view.put("environment", parse(set.getEnvironmentJson()));
        view.put("judging", parse(set.getJudgingJson()));
        view.put("knownGaps", parse(set.getKnownGapsJson()));
        view.put("samples", parse(set.getSamplesJson()));
        return view;
    }

    private void deactivateOthers(String keepVersion) {
        for (AiEvalCaseSet other : repository.findByActiveTrue()) {
            if (!keepVersion.equals(other.getVersion())) {
                other.setActive(Boolean.FALSE);
                other.setUpdatedAt(LocalDateTime.now());
                repository.save(other);
            }
        }
    }

    private String write(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(node);
        } catch (Exception e) {
            throw new IllegalArgumentException("序列化失败: " + e.getMessage());
        }
    }

    /** 解析失败返回 null 而不是抛异常：历史数据格式异常不该让整个接口 500 */
    private JsonNode parse(String json) {
        if (!StringUtils.hasText(json)) {
            return null;
        }
        try {
            return objectMapper.readTree(json);
        } catch (Exception e) {
            log.warn("用例集字段解析失败: {}", e.getMessage());
            return null;
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }
}
