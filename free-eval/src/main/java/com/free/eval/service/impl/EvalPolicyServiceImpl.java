package com.free.eval.service.impl;

import com.free.eval.model.document.AiEvalPolicy;
import com.free.eval.repository.AiEvalPolicyRepository;
import com.free.eval.service.EvalPolicyService;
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
 * 判据存取实现。
 * <p>
 * 库为空时有 bootstrap 默认值：新环境（或误删数据）仍能跑评测，不会因为「没有判据」直接停摆。
 * 但返回到处都带 {@code source} 字段 —— 读的是库里那份还是兜底那份，调用方必须能分辨，
 * 否则「为什么改库不生效」会变成排查噩梦。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EvalPolicyServiceImpl implements EvalPolicyService {

    private final AiEvalPolicyRepository repository;

    /**
     * 兜底判据（**只是起点，不是权威**）。
     * <p>
     * 值来自 2026-11-24 这轮「只看页面是否可用」的定稿：结构合法 + 有数据来源 + 真渲染通过。
     * 之后任何调整都应写进库，而不是回来改这里。
     */
    private static final List<String> BOOTSTRAP_USABLE_CHECKS = List.of(
            "sse", "parseOk", "schema", "validated", "errors", "truncated",
            "hasDataSource", "forbidInventedApis", "applySmoke");

    private static final List<String> BOOTSTRAP_SCHEMA_CHECKS = List.of(
            "parseOk", "schema", "validated", "errors", "truncated");

    private static final List<String> BOOTSTRAP_DATA_COMPONENTS = List.of(
            "DataCard", "MetricCard", "ChartPro", "BarChart", "ColumnChart",
            "LineChart", "PieChart", "TablePro", "Table", "List");

    /**
     * 漂移阈值兜底值。
     * <p>
     * 与 {@code scripts/eval/drift-lib.mjs} 的原常量保持一致：库里有值以库为准，
     * 这两个数字只保证「刚部署、还没写判据」时脚本仍能跑。
     */
    private static final Double BOOTSTRAP_DRIFT_THRESHOLD = 0.35;

    /** 允许破坏性变更的用例兜底值（历史遗留，进库后应当逐步清空） */
    private static final List<String> BOOTSTRAP_ALLOWED_BREAKING = List.of("P2-G08", "P2-G10");

    @Override
    public Map<String, Object> activePolicy() {
        AiEvalPolicy stored;
        try {
            stored = repository.findFirstByActiveTrueOrderByUpdatedAtDesc().orElse(null);
        } catch (RuntimeException e) {
            log.warn("读取判据失败，使用 bootstrap 默认值: {}", e.getMessage());
            return bootstrap("读取失败：" + e.getMessage());
        }
        if (stored == null) {
            return bootstrap("库里没有生效判据");
        }
        Map<String, Object> view = view(stored);
        view.put("source", "mongo");
        return view;
    }

    @Override
    public List<Map<String, Object>> versions() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (AiEvalPolicy policy : repository.findAllByOrderByCreatedAtDesc()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("version", policy.getVersion());
            row.put("active", Boolean.TRUE.equals(policy.getActive()));
            row.put("usableChecks", policy.getUsableChecks());
            row.put("minUsableRate", policy.getMinUsableRate());
            row.put("allowedUnusableCases", policy.getAllowedUnusableCases());
            // 漂移口径也进版本列表：改阈值会改变历史 run 的可比性，必须能追溯
            row.put("driftThreshold", policy.getDriftThreshold());
            row.put("allowedBreaking", policy.getAllowedBreaking());
            row.put("updatedBy", policy.getUpdatedBy());
            row.put("createdAt", policy.getCreatedAt());
            row.put("updatedAt", policy.getUpdatedAt());
            rows.add(row);
        }
        return rows;
    }

    @Override
    public Map<String, Object> save(Map<String, Object> body, String username, boolean activate) {
        if (body == null || body.isEmpty()) {
            throw new IllegalArgumentException("判据内容不能为空");
        }
        String version = text(body.get("version"));
        if (!StringUtils.hasText(version)) {
            throw new IllegalArgumentException("version 不能为空（判据变更必须可追溯）");
        }
        List<String> usableChecks = stringList(body.get("usableChecks"));
        if (usableChecks.isEmpty()) {
            // 空列表意味着「什么都算可用」，通过率恒 100% —— 这种判据比没有判据更危险
            throw new IllegalArgumentException("usableChecks 不能为空：否则任何结果都会被判为可用");
        }
        AiEvalPolicy policy = repository.findByVersion(version).orElseGet(AiEvalPolicy::new);
        boolean created = policy.getId() == null;
        policy.setVersion(version);
        policy.setUsableChecks(usableChecks);
        List<String> schemaChecks = stringList(body.get("schemaChecks"));
        policy.setSchemaChecks(schemaChecks.isEmpty() ? BOOTSTRAP_SCHEMA_CHECKS : schemaChecks);
        List<String> dataComponents = stringList(body.get("dataComponentTypes"));
        policy.setDataComponentTypes(
                dataComponents.isEmpty() ? BOOTSTRAP_DATA_COMPONENTS : dataComponents);
        policy.setMinUsableRate(number(body.get("minUsableRate")));
        policy.setAllowedUnusableCases(stringList(body.get("allowedUnusableCases")));
        policy.setApiUrlPrefixes(stringList(body.get("apiUrlPrefixes")));
        // 漂移阈值 / 豁免名单 / 默认告警上限：传了就覆盖，没传保留原值（null 表示用兜底）
        Double driftThreshold = number(body.get("driftThreshold"));
        policy.setDriftThreshold(driftThreshold == null ? null : clampThreshold(driftThreshold));
        if (body.containsKey("allowedBreaking")) {
            policy.setAllowedBreaking(stringList(body.get("allowedBreaking")));
        }
        Integer maxWarnings = intOrNull(body.get("defaultMaxWarnings"));
        policy.setDefaultMaxWarnings(maxWarnings);
        policy.setUpdatedBy(username);
        policy.setUpdatedAt(LocalDateTime.now());
        if (created) {
            policy.setCreatedAt(LocalDateTime.now());
        }
        if (activate) {
            policy.setActive(Boolean.TRUE);
        } else if (policy.getActive() == null) {
            policy.setActive(Boolean.FALSE);
        }
        repository.save(policy);
        if (activate) {
            deactivateOthers(version);
        }
        log.info("判据已保存 version={} checks={} activate={} by={}",
                version, usableChecks.size(), activate, username);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("version", version);
        result.put("usableChecks", usableChecks);
        result.put("active", Boolean.TRUE.equals(policy.getActive()));
        result.put("created", created);
        return result;
    }

    @Override
    public Map<String, Object> activate(String version, String username) {
        AiEvalPolicy policy = repository.findByVersion(version)
                .orElseThrow(() -> new IllegalArgumentException("判据版本不存在: " + version));
        policy.setActive(Boolean.TRUE);
        policy.setUpdatedAt(LocalDateTime.now());
        repository.save(policy);
        deactivateOthers(version);
        log.info("判据生效版本切换为 {} by={}", version, username);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("version", version);
        result.put("active", true);
        return result;
    }

    private Map<String, Object> bootstrap(String reason) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("version", "bootstrap");
        view.put("active", true);
        view.put("usableChecks", BOOTSTRAP_USABLE_CHECKS);
        view.put("schemaChecks", BOOTSTRAP_SCHEMA_CHECKS);
        view.put("dataComponentTypes", BOOTSTRAP_DATA_COMPONENTS);
        view.put("minUsableRate", null);
        view.put("allowedUnusableCases", List.of());
        view.put("apiUrlPrefixes", List.of());
        // 兜底也要把这三项给出来，否则脚本读不到就得各写一份常量，等于又散回代码里
        view.put("driftThreshold", BOOTSTRAP_DRIFT_THRESHOLD);
        view.put("allowedBreaking", BOOTSTRAP_ALLOWED_BREAKING);
        view.put("defaultMaxWarnings", null);
        view.put("source", "bootstrap");
        view.put("note", reason + "，当前用的是内置默认判据；改库后立即以库为准");
        return view;
    }

    private Map<String, Object> view(AiEvalPolicy policy) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("version", policy.getVersion());
        view.put("active", Boolean.TRUE.equals(policy.getActive()));
        view.put("usableChecks", policy.getUsableChecks());
        view.put("schemaChecks", policy.getSchemaChecks());
        view.put("dataComponentTypes", policy.getDataComponentTypes());
        view.put("minUsableRate", policy.getMinUsableRate());
        view.put("allowedUnusableCases", policy.getAllowedUnusableCases());
        view.put("apiUrlPrefixes", policy.getApiUrlPrefixes());
        view.put("driftThreshold", policy.getDriftThreshold() == null
                ? BOOTSTRAP_DRIFT_THRESHOLD : policy.getDriftThreshold());
        view.put("allowedBreaking", policy.getAllowedBreaking() == null
                ? BOOTSTRAP_ALLOWED_BREAKING : policy.getAllowedBreaking());
        view.put("defaultMaxWarnings", policy.getDefaultMaxWarnings());
        view.put("updatedBy", policy.getUpdatedBy());
        view.put("updatedAt", policy.getUpdatedAt());
        return view;
    }

    private void deactivateOthers(String keepVersion) {
        for (AiEvalPolicy other : repository.findByActiveTrue()) {
            if (!keepVersion.equals(other.getVersion())) {
                other.setActive(Boolean.FALSE);
                other.setUpdatedAt(LocalDateTime.now());
                repository.save(other);
            }
        }
    }

    private static List<String> stringList(Object value) {
        List<String> result = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) {
                if (item != null && StringUtils.hasText(String.valueOf(item))) {
                    result.add(String.valueOf(item));
                }
            }
        }
        return result;
    }

    private static Double number(Object value) {
        if (value instanceof Number n) {
            return n.doubleValue();
        }
        if (value instanceof String s && StringUtils.hasText(s)) {
            try {
                return Double.parseDouble(s);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    /** 阈值必须落在 0~1：越界不是"更严格"，是算错（负阈值会把一切都判成稳定） */
    private static Double clampThreshold(Double value) {
        if (value == null) {
            return null;
        }
        return Math.max(0d, Math.min(1d, value));
    }

    private static Integer intOrNull(Object value) {
        if (value instanceof Number n) {
            return n.intValue();
        }
        if (value instanceof String s && StringUtils.hasText(s)) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
