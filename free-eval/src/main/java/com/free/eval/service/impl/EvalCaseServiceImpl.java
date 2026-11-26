package com.free.eval.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.free.eval.model.document.AiEvalCaseSet;
import com.free.eval.repository.AiEvalCaseSetRepository;
import com.free.eval.service.EvalCaseService;
import com.free.eval.support.ExpectKeys;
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
        // 导入时逐条校验 expect 键：未知键会被 translate 静默忽略，
        // 结果是"题里写了断言、其实从未执行"，而看板一切正常。
        // 宁可导入失败，也不要让这种题进库。
        for (JsonNode sample : samples) {
            validateExpectKeys(sample);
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
    public Map<String, Object> upsertSample(String version, JsonNode sample, String username) {
        if (sample == null || !sample.isObject()) {
            throw new IllegalArgumentException("sample 必须是 JSON 对象");
        }
        String id = text(sample, "id");
        if (!StringUtils.hasText(id)) {
            throw new IllegalArgumentException("sample.id 不能为空");
        }
        if (!StringUtils.hasText(text(sample, "prompt"))) {
            throw new IllegalArgumentException("sample.prompt（需求原文）不能为空：没有输入就测不出东西");
        }
        // 单条保存与导入同一口径：未知键当场拒绝，并给拼写候选
        validateExpectKeys(sample);
        AiEvalCaseSet set = requireSet(version);
        ArrayNode samples = writableSamples(set);

        boolean created = true;
        for (int i = 0; i < samples.size(); i++) {
            JsonNode existing = samples.get(i);
            if (existing != null && id.equals(text(existing, "id"))) {
                samples.set(i, sample);
                created = false;
                break;
            }
        }
        if (created) {
            samples.add(sample);
        }
        set.setSamplesJson(write(samples));
        set.setSampleCount(samples.size());
        set.setUpdatedAt(LocalDateTime.now());
        repository.save(set);
        log.info("用例已保存 version={} id={} created={} total={} by={}",
                set.getVersion(), id, created, samples.size(), username);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("version", set.getVersion());
        result.put("id", id);
        result.put("sampleCount", samples.size());
        result.put("created", created);
        return result;
    }

    @Override
    public Map<String, Object> deleteSample(String version, String sampleId, String username) {
        if (!StringUtils.hasText(sampleId)) {
            throw new IllegalArgumentException("sampleId 不能为空");
        }
        AiEvalCaseSet set = requireSet(version);
        ArrayNode samples = writableSamples(set);

        boolean removed = false;
        for (int i = samples.size() - 1; i >= 0; i--) {
            JsonNode existing = samples.get(i);
            if (existing != null && sampleId.equals(text(existing, "id"))) {
                samples.remove(i);
                removed = true;
            }
        }
        if (!removed) {
            throw new IllegalArgumentException("用例不存在: " + sampleId);
        }
        if (samples.isEmpty()) {
            // 空题库看起来「正常」，实际什么都测不了；宁可拒绝并让人先加用例
            throw new IllegalArgumentException("不能删除最后一条用例：空用例集无法评测");
        }
        set.setSamplesJson(write(samples));
        set.setSampleCount(samples.size());
        set.setUpdatedAt(LocalDateTime.now());
        repository.save(set);
        log.info("用例已删除 version={} id={} 剩余={} by={}",
                set.getVersion(), sampleId, samples.size(), username);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("version", set.getVersion());
        result.put("id", sampleId);
        result.put("sampleCount", samples.size());
        result.put("deleted", true);
        return result;
    }

    /** 取目标版本：显式 version 优先，为空则用生效版本 */
    private AiEvalCaseSet requireSet(String version) {
        AiEvalCaseSet set = StringUtils.hasText(version)
                ? repository.findByVersion(version).orElse(null)
                : repository.findFirstByActiveTrueOrderByUpdatedAtDesc().orElse(null);
        if (set == null) {
            throw new IllegalArgumentException(StringUtils.hasText(version)
                    ? "用例集版本不存在: " + version
                    : "库里没有生效用例集，请先导入一份再编辑");
        }
        return set;
    }

    /** 把库里的 samples 读成可修改的数组（解析失败当作空数组，由调用方决定后果） */
    private ArrayNode writableSamples(AiEvalCaseSet set) {
        ArrayNode samples = objectMapper.createArrayNode();
        JsonNode parsed = parse(set.getSamplesJson());
        if (parsed != null && parsed.isArray()) {
            parsed.forEach(samples::add);
        }
        return samples;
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

    /**
     * 校验单条用例的 {@code expect} 键。
     * <p>
     * 为什么不放在运行时：{@code ExpectAssertions.translate} 认不出的键会静默忽略，
     * 那条断言等于没写，而看板一切正常 —— 这是最难发现的一类问题。
     * 但运行期抛错会让整次评测失败（老数据、直接改库都可能带旧键），代价太大。
     * 所以在**写入侧**严格、读取侧宽容。
     */
    private void validateExpectKeys(JsonNode sample) {
        if (sample == null) {
            return;
        }
        JsonNode expect = sample.get("expect");
        if (expect == null || !expect.isObject()) {
            return;
        }
        java.util.Set<String> keys = new java.util.LinkedHashSet<>();
        expect.fieldNames().forEachRemaining(keys::add);
        ExpectKeys.validate(keys);
    }
}
