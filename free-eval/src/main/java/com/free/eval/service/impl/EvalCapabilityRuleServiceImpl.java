package com.free.eval.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.eval.model.document.AiEvalCapabilityRule;
import com.free.eval.repository.AiEvalBaselineRepository;
import com.free.eval.repository.AiEvalRunRepository;
import com.free.eval.repository.AiEvalCapabilityRuleRepository;
import com.free.eval.service.EvalCapabilityRuleService;
import com.free.eval.service.EvalCaseService;
import com.free.eval.support.CapabilityRuleEngine;
import com.free.eval.support.SchemaFacts;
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
 * 能力规则实现。
 * <p>
 * 兜底策略与判据一致：库为空时给一份内置规则，保证「刚部署、还没配规则」时评测仍能跑；
 * 但响应必带 {@code source=bootstrap}，否则"为什么改库不生效"会变成排查噩梦。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EvalCapabilityRuleServiceImpl implements EvalCapabilityRuleService {

    /**
     * 内置规则：只描述平台结构，不点任何业务资源。
     * <p>
     * 这批标签是从现有 11 条用例的需求里归纳出来的（筛选/指标卡/趋势/表格/分页/标签页/排行/极简），
     * 之后新增能力往库里加即可，不必改代码。
     */
    private static final String BOOTSTRAP_RULES = """
            {
              "filter":      { "checks": [ { "verb": "assert.hasType", "types": ["SearchForm","FilterForm"], "min": 1 } ] },
              "kpi":         { "checks": [ { "verb": "assert.minTypeCount", "types": ["DataCard","MetricCard"], "min": 2 } ] },
              "trend":       { "checks": [ { "verb": "assert.hasSeriesType", "types": ["bar","line"] },
                                            { "verb": "assert.forbidSeriesType", "types": ["column"] } ] },
              "table":       { "checks": [ { "verb": "assert.minTypeCount", "types": ["TablePro","Table"], "min": 1 },
                                            { "verb": "assert.minColumns", "min": 3 } ] },
              "pagination":  { "checks": [ { "verb": "assert.hasType", "types": ["Pagination"], "min": 1 } ] },
              "tabs":        { "checks": [ { "verb": "assert.childRule", "parent": "Tabs", "child": "TabPanelPage" },
                                            { "verb": "assert.forbidFlat", "parent": "PageContainer", "child": "TabPanelPage" } ] },
              "ranking":     { "checks": [ { "verb": "assert.minTypeCount", "types": ["TablePro","Table"], "min": 1 } ] },
              "dataBound":   { "checks": [ { "verb": "assert.hasBinding", "scope": "dataComponents" } ] },
              "noExtra":     { "checks": [ { "verb": "assert.forbidType", "types": ["Button"] } ] },
              "minimal":     { "checks": [ { "verb": "assert.forbidType", "types": ["DataCard","ChartPro","TablePro"] } ] }
            }
            """;

    private final AiEvalCapabilityRuleRepository repository;
    private final EvalCaseService evalCaseService;
    private final AiEvalBaselineRepository baselineRepository;
    private final AiEvalRunRepository runRepository;
    private final ObjectMapper objectMapper;



    /**
     * 「数据组件」口径：试跑与真实评测必须用同一套，否则试跑结论对不上实际。
     * 与 {@code EvalPolicyServiceImpl.BOOTSTRAP_DATA_COMPONENTS} 保持一致。
     */
    private static final java.util.Set<String> DATA_COMPONENT_TYPES = java.util.Set.of(
            "DataCard", "MetricCard", "ChartPro", "BarChart", "ColumnChart",
            "LineChart", "PieChart", "TablePro", "Table", "List");

    @Override
    public Map<String, Object> active() {
        try {
            AiEvalCapabilityRule stored = repository.findFirstByActiveTrueOrderByUpdatedAtDesc()
                    .orElse(null);
            if (stored != null) {
                return view(stored, true, "mongo");
            }
        } catch (RuntimeException e) {
            log.warn("读取能力规则失败，使用内置兜底: {}", e.getMessage());
            return bootstrap("读取失败：" + e.getMessage());
        }
        return bootstrap("库里没有生效规则");
    }

    @Override
    public List<Map<String, Object>> versions() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (AiEvalCapabilityRule rule : repository.findAllByOrderByCreatedAtDesc()) {
            rows.add(view(rule, false, "mongo"));
        }
        return rows;
    }

    @Override
    public Map<String, Object> save(Map<String, Object> body, String username) {
        if (body == null || body.isEmpty()) {
            throw new IllegalArgumentException("规则内容不能为空");
        }
        String version = text(body.get("version"));
        if (!StringUtils.hasText(version)) {
            throw new IllegalArgumentException("version 不能为空（规则变更必须可追溯）");
        }
        JsonNode rules = toNode(body.get("rules"));
        if (rules == null || !rules.isObject() || rules.isEmpty()) {
            throw new IllegalArgumentException("rules 必须是非空对象：{capability: {checks: [...]}}");
        }
        validate(rules);

        AiEvalCapabilityRule rule = repository.findByVersion(version)
                .orElseGet(AiEvalCapabilityRule::new);
        boolean created = rule.getId() == null;
        rule.setVersion(version);
        rule.setRulesJson(write(rules));
        rule.setNote(text(body.get("note")));
        rule.setUpdatedBy(username);
        rule.setUpdatedAt(LocalDateTime.now());
        boolean activate = body.get("activate") == null
                || Boolean.parseBoolean(String.valueOf(body.get("activate")));
        if (activate) {
            rule.setActive(Boolean.TRUE);
        } else if (rule.getActive() == null) {
            rule.setActive(Boolean.FALSE);
        }
        if (created) {
            rule.setCreatedAt(LocalDateTime.now());
        }
        repository.save(rule);
        if (activate) {
            deactivateOthers(version);
        }
        log.info("能力规则已保存 version={} capabilities={} activate={} by={}",
                version, rules.size(), activate, username);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("version", version);
        result.put("capabilities", rules.size());
        result.put("active", Boolean.TRUE.equals(rule.getActive()));
        result.put("created", created);
        return result;
    }

    @Override
    public Map<String, Object> activate(String version, String username) {
        AiEvalCapabilityRule rule = repository.findByVersion(version)
                .orElseThrow(() -> new IllegalArgumentException("规则版本不存在: " + version));
        rule.setActive(Boolean.TRUE);
        rule.setUpdatedAt(LocalDateTime.now());
        repository.save(rule);
        deactivateOthers(version);
        log.info("能力规则生效版本切换为 {} by={}", version, username);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("version", version);
        result.put("active", true);
        return result;
    }

    /**
     * 试跑：对历史基线的 schema 求值。
     * <p>
     * {@code before} 用"该用例是否结构合法"（来自最近一次 run 的 cases），
     * {@code after} 用新规则判定。两者都拿得到才能说"这条改动会让哪几条从通过变失败"。
     */
    @Override
    public Map<String, Object> dryRun(Map<String, Object> body) {
        String version = body == null ? null : text(body.get("version"));
        JsonNode rules = StringUtils.hasText(version)
                ? rulesOf(version)
                : toNode(active().get("rules"));
        if (rules == null || !rules.isObject()) {
            throw new IllegalArgumentException("规则不存在或格式错误");
        }
        String baselineRunId = body == null ? null : text(body.get("baselineRunId"));
        // "latest" 当字面量处理：约定比让人记 runId 更实用。
        boolean useLatest = !StringUtils.hasText(baselineRunId)
                || "latest".equalsIgnoreCase(baselineRunId);
        // 直接读基线文档里的 schemasJson。
        // 为什么不复用 EvalBaselineService：那套带审批流/合并等写侧职责，
        // 试跑只需要"只读地拿上次那批 schema"，为它依赖整套写侧逻辑不值得。
        var baselineDoc = useLatest
                ? baselineRepository.findAllByOrderByCreatedAtDesc().stream().findFirst().orElse(null)
                : baselineRepository.findByRunId(baselineRunId).orElse(null);
        if (baselineDoc == null) {
            throw new IllegalArgumentException("没有可用基线，无法试跑：请先跑一次评测");
        }
        JsonNode schemas = tryRead(baselineDoc.getSchemasJson());
        if (schemas == null || !schemas.isObject()) {
            throw new IllegalArgumentException("基线里的 schemas 无法解析，无法试跑：" + baselineDoc.getRunId());
        }
        Map<String, List<String>> capabilitiesByCase = capabilitiesOf(body);
        // before：最近一次 run 里该用例是否通过。没有它，"试跑"只能回答
        // "用新规则算，这条过不过"，回答不了**真正想问的那句**「会不会从通过变成失败」。
        // 取不到（还没跑过评测）时给 null，前端显示"—"。
        Map<String, Boolean> passedByCase = latestPassedByCase();

        List<Map<String, Object>> rows = new ArrayList<>();
        int affected = 0;
        int regressions = 0;
        var fields = schemas.fields();
        while (fields.hasNext()) {
            var entry = fields.next();
            String caseId = entry.getKey();
            List<String> capabilities = capabilitiesByCase.getOrDefault(caseId, List.of());
            if (capabilities.isEmpty()) {
                // 用例没声明能力标签：新规则对它无影响，不列入结果噪音
                continue;
            }
            SchemaFacts facts = SchemaFacts.of(entry.getValue());
            facts.markDataComponents(DATA_COMPONENT_TYPES);
            Map<String, List<CapabilityRuleEngine.Check>> checks =
                    CapabilityRuleEngine.runAll(rules, capabilities, facts);
            boolean after = checks.values().stream().allMatch(CapabilityRuleEngine::allPassed);
            Boolean before = passedByCase.get(caseId);
            boolean changed = before != null && before != after;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("caseId", caseId);
            row.put("capabilities", capabilities);
            row.put("before", before == null ? null : (before ? "pass" : "fail"));
            row.put("after", after ? "pass" : "fail");
            row.put("changed", changed);
            row.put("checks", checks);
            rows.add(row);
            if (!after) {
                affected++;
            }
            // 回归（原本通过、新规则判失败）是最需要人看一眼的一类，单独计数
            if (before != null && before && !after) {
                regressions++;
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("version", StringUtils.hasText(version) ? version : active().get("version"));
        result.put("baselineRunId", baselineDoc.getRunId());
        // total = 参与试跑的用例数（声明了能力标签的）；affected = 新规则下不通过的；
        // regressions = 从通过变失败的。三者语义不同，不要合并成一个数。
        result.put("total", rows.size());
        result.put("affected", affected);
        result.put("regressions", regressions);
        result.put("cases", rows);
        return result;
    }

    /**
     * 最近一次 run 的逐用例通过结果（{@code {caseId: passed}}）。
     * <p>
     * 数据直接取自 {@code ai_eval_runs} 的 payload（{@code schema.cases[].passed}）。
     * 原来这里是经「漂移服务」转一手读的——那层是为结构比对服务的，已经废弃；
     * 试跑只需要一个布尔值，不必为它多绕一个服务。
     * <p>
     * 读不到就返回空 map：试跑退化为"只看新规则"，不因此失败。
     */
    private Map<String, Boolean> latestPassedByCase() {
        Map<String, Boolean> result = new LinkedHashMap<>();
        try {
            var latest = runRepository.findTop200ByOrderByGeneratedAtDesc();
            if (latest == null || latest.isEmpty()) {
                return result;
            }
            var payload = tryRead(latest.get(0).getPayloadJson());
            if (payload == null) {
                return result;
            }
            JsonNode cases = payload.path("schema").path("cases");
            if (!cases.isArray()) {
                return result;
            }
            for (JsonNode node : cases) {
                String id = node.path("id").asText("");
                if (!id.isBlank() && node.has("passed")) {
                    result.put(id, node.path("passed").asBoolean(false));
                }
            }
        } catch (RuntimeException e) {
            log.debug("读取最近一次评测的用例通过情况失败（试跑降级为只看新规则）: {}", e.getMessage());
        }
        return result;
    }

    /** 解析失败返回 null：库里的历史数据可能损坏，一条坏数据不该让试跑直接 500 */
    private JsonNode tryRead(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(json);
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public JsonNode rulesOf(String version) {
        if (!StringUtils.hasText(version)) {
            return toNode(active().get("rules"));
        }
        return repository.findByVersion(version)
                .map(item -> parse(item.getRulesJson()))
                .orElse(null);
    }

    // ------------------------------------------------------------------ 内部

    /**
     * 校验规则：动词必须在白名单、参数类型正确。
     * <p>
     * 不做"未知动词跳过"的宽容：拼错的动词会静默变成"永远通过"，
     * 那是比保存失败严重得多的错误。
     */
    private void validate(JsonNode rules) {
        var fields = rules.fields();
        while (fields.hasNext()) {
            var entry = fields.next();
            String capability = entry.getKey();
            if (!StringUtils.hasText(capability)) {
                throw new IllegalArgumentException("能力标签不能为空");
            }
            JsonNode checks = entry.getValue().get("checks");
            if (checks == null || !checks.isArray() || checks.isEmpty()) {
                throw new IllegalArgumentException(
                        "能力「" + capability + "」的 checks 不能为空");
            }
            int index = 0;
            for (JsonNode check : checks) {
                index++;
                String verb = check.path("verb").asText("");
                if (!CapabilityRuleEngine.verbs().contains(verb)) {
                    throw new IllegalArgumentException("能力「" + capability + "」第 " + index
                            + " 条 check 的动词不在白名单: " + verb);
                }
            }
        }
    }

    private void deactivateOthers(String keepVersion) {
        for (AiEvalCapabilityRule other : repository.findByActiveTrue()) {
            if (!keepVersion.equals(other.getVersion())) {
                other.setActive(Boolean.FALSE);
                other.setUpdatedAt(LocalDateTime.now());
                repository.save(other);
            }
        }
    }

    /**
     * 能力标签从哪来：优先请求体，其次生效用例集里每个样本的 {@code capabilities}。
     * <p>
     * 用例的 {@code expect.capabilities} 是唯一真源——试跑必须按"这些题实际声明了什么"来判，
     * 否则试跑的结论和真实评测对不上。
     */
    private Map<String, List<String>> capabilitiesOf(Map<String, Object> body) {
        Map<String, List<String>> result = new LinkedHashMap<>();
        Object raw = body == null ? null : body.get("capabilities");
        if (raw instanceof Map<?, ?> map) {
            map.forEach((key, value) -> result.put(String.valueOf(key), asStrings(value)));
            return result;
        }
        Map<String, Object> active = evalCaseService.activeSetView();
        if (active != null && active.get("samples") instanceof JsonNode samples) {
            for (JsonNode sample : samples) {
                String id = sample.path("id").asText("");
                if (id.isBlank()) {
                    continue;
                }
                JsonNode expect = sample.get("expect");
                List<String> capabilities = new ArrayList<>();
                if (expect != null) {
                    JsonNode node = expect.get("capabilities");
                    if (node != null && node.isArray()) {
                        node.forEach(item -> capabilities.add(item.asText()));
                    }
                }
                result.put(id, capabilities);
            }
        }
        return result;
    }

    private Map<String, Object> dataComponentTypes() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("types", DATA_COMPONENT_TYPES);
        return result;
    }

    private Map<String, Object> bootstrap(String reason) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("version", "bootstrap");
        view.put("active", true);
        view.put("rules", parse(BOOTSTRAP_RULES));
        view.put("source", "bootstrap");
        view.put("note", reason + "，当前用的是内置规则；改库后立即以库为准");
        return view;
    }

    private Map<String, Object> view(AiEvalCapabilityRule rule, boolean withRules, String source) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("version", rule.getVersion());
        view.put("active", Boolean.TRUE.equals(rule.getActive()));
        view.put("note", rule.getNote());
        view.put("updatedBy", rule.getUpdatedBy());
        view.put("updatedAt", rule.getUpdatedAt());
        view.put("source", source);
        if (withRules) {
            JsonNode rules = parse(rule.getRulesJson());
            view.put("rules", rules);
            view.put("capabilities", rules == null ? 0 : rules.size());
        } else {
            JsonNode rules = parse(rule.getRulesJson());
            view.put("capabilities", rules == null ? 0 : rules.size());
        }
        return view;
    }

    private JsonNode parse(String json) {
        if (!StringUtils.hasText(json)) {
            return null;
        }
        try {
            return objectMapper.readTree(json);
        } catch (Exception e) {
            log.warn("能力规则解析失败: {}", e.getMessage());
            return null;
        }
    }

    private JsonNode toNode(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof JsonNode node) {
            return node;
        }
        try {
            return objectMapper.valueToTree(value);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private String write(JsonNode node) {
        try {
            return objectMapper.writeValueAsString(node);
        } catch (Exception e) {
            throw new IllegalArgumentException("规则序列化失败: " + e.getMessage());
        }
    }

    private static List<String> asStrings(Object value) {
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

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value).trim();
    }
}
