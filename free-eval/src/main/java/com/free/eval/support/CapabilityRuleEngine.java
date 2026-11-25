package com.free.eval.support;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 能力规则引擎：执行「动词」。
 * <p>
 * 这是「判据进库」这件事能成立的**根本原因**：库里存的不是可执行代码，
 * 而是「动词 + 参数」的声明式组合。代码里只需要这批动词的实现——
 * 它们要单测、要 review，所以不能进库；而"哪个需求该具备哪种能力"属于口径，必须进库。
 * <p>
 * 加一种能力 = 写一段 JSON；加一个**动词**才动代码。这条边界是可扩展的正确位置。
 * <p>
 * ⚠️ 动词白名单是封闭的：库里出现未知动词一律判失败（见 {@link #run}）。
 * 不做"忽略未知动词"的宽容——那会让拼错的规则静默变成"永远通过"。
 */
public final class CapabilityRuleEngine {

    /** 一条断言的结果 */
    public record Check(String verb, boolean ok, String detail) {
    }

    private CapabilityRuleEngine() {
    }

    /**
     * 执行一组 check。
     *
     * @param checks 规则里的 {@code checks: [{verb, ...params}]}
     * @return 逐条结果；顺序与规则一致，便于页面按行展示
     */
    public static List<Check> run(JsonNode checks, SchemaFacts facts) {
        List<Check> results = new ArrayList<>();
        if (checks == null || !checks.isArray()) {
            return results;
        }
        for (JsonNode check : checks) {
            String verb = check.path("verb").asText("");
            results.add(switch (verb) {
                case "assert.hasType" -> hasType(check, facts);
                case "assert.forbidType" -> forbidType(check, facts);
                case "assert.minTypeCount" -> typeCount(check, facts, true);
                case "assert.maxTypeCount" -> typeCount(check, facts, false);
                case "assert.childRule" -> childRule(check, facts);
                case "assert.forbidFlat" -> forbidFlat(check, facts);
                case "assert.minColumns" -> minColumns(check, facts);
                case "assert.maxColumns" -> maxColumns(check, facts);
                case "assert.hasSeriesType" -> seriesType(check, facts, true);
                case "assert.forbidSeriesType" -> seriesType(check, facts, false);
                case "assert.hasBinding" -> hasBinding(check, facts);
                case "assert.minSelectOptions" -> minSelectOptions(check, facts);
                case "assert.apiContains" -> apiContains(check, facts);
                case "assert.hasDataSource" -> hasResource(check, facts);
                case "assert.hasDict" -> hasDict(check, facts);
                case "assert.hasVariable" -> hasVariable(check, facts);
                case "assert.hasField" -> hasField(check, facts);
                case "assert.maxChartGrids" -> maxChartGrids(check, facts);
                case "assert.hasStyleKey" -> hasStyleKey(check, facts);
                case "assert.forbidInventedApis" -> forbidInventedApis(check, facts);
                default -> new Check(verb, false, "未知动词: " + verb + "（动词白名单见 CapabilityRuleEngine）");
            });
        }
        return results;
    }

    /** 一组 check 是否全部通过 */
    public static boolean allPassed(List<Check> checks) {
        if (checks == null) {
            return true;
        }
        for (Check check : checks) {
            if (!check.ok()) {
                return false;
            }
        }
        return true;
    }

    /**
     * 执行整份规则：{@code {capability: {checks: [...]}}}。
     *
     * @param capabilities 该用例声明具备的能力标签；为空表示不做能力断言（返回空结果）
     * @return capability → 逐条结果
     */
    public static Map<String, List<Check>> runAll(JsonNode rules, List<String> capabilities,
                                                  SchemaFacts facts) {
        Map<String, List<Check>> result = new LinkedHashMap<>();
        if (rules == null || !rules.isObject() || capabilities == null || capabilities.isEmpty()) {
            return result;
        }
        for (String capability : capabilities) {
            JsonNode rule = rules.get(capability);
            if (rule == null) {
                // 用例声明了库里没有的能力标签：这本身是配置错误，必须暴露出来，
                // 否则"能力没被测"会静默发生（看起来全通过，其实什么都没验）。
                result.put(capability, List.of(
                        new Check("capability", false, "能力规则库里没有这个标签: " + capability)));
                continue;
            }
            result.put(capability, run(rule.get("checks"), facts));
        }
        return result;
    }

    // ------------------------------------------------------------------ 动词实现

    /**
     * 「这些类型里至少出现 min 种」。
     * <p>
     * 注意与 {@code minTypeCount} 的语义差别：
     * <ul>
     *   <li>{@code hasType [SearchForm,FilterForm] min=1} → 两者有其一即可（"有筛选"）；</li>
     *   <li>{@code minTypeCount [DataCard] min=2} → DataCard 元素要有 2 个（"3 张指标卡"）。</li>
     * </ul>
     * 混用这两个语义会让"两张指标卡"被算成"两种组件"。
     */
    private static Check hasType(JsonNode check, SchemaFacts facts) {
        List<String> types = strings(check.get("types"));
        int min = check.path("min").asInt(1);
        long present = types.stream().filter(type -> facts.countOfType(type) > 0).count();
        return new Check("assert.hasType", present >= min,
                "出现 " + present + " / 需要 " + min + " 种（" + String.join("|", types) + "）");
    }

    private static Check forbidType(JsonNode check, SchemaFacts facts) {
        List<String> types = strings(check.get("types"));
        List<String> hit = types.stream().filter(type -> facts.countOfType(type) > 0).toList();
        return new Check("assert.forbidType", hit.isEmpty(),
                hit.isEmpty() ? "未出现" : "出现了 " + String.join(",", hit));
    }

    private static Check typeCount(JsonNode check, SchemaFacts facts, boolean isMin) {
        List<String> types = strings(check.get("types"));
        int limit = check.path(isMin ? "min" : "max").asInt(1);
        // 数**元素个数**而不是类型个数：minTypeCount [DataCard] min=2 问的是"两张指标卡"
        int count = facts.countOfTypes(new java.util.LinkedHashSet<>(types));
        boolean ok = isMin ? count >= limit : count <= limit;
        return new Check(isMin ? "assert.minTypeCount" : "assert.maxTypeCount", ok,
                count + (isMin ? " >= " : " <= ") + limit + "（" + String.join("|", types) + "）");
    }

    /**
     * 父子规则：
     * <ul>
     *   <li>默认（{@code forbidden=false}）：存在某个 parent 下面挂着 child；</li>
     *   <li>{@code forbidden=true}：不存在任何 parent 下面挂 child。</li>
     * </ul>
     * 没有任何 parent 时，"必须挂"判失败、"不许挂"判通过——这是刻意的不对称：
     * 缺容器是缺陷，容器都没有自然谈不上挂错。
     */
    private static Check childRule(JsonNode check, SchemaFacts facts) {
        String parent = check.path("parent").asText("");
        String child = check.path("child").asText("");
        boolean forbidden = check.path("forbidden").asBoolean(false);
        long parents = facts.types().contains(parent) ? 1 : 0;
        boolean pairExists = facts.childPairs().contains(parent + ">" + child);
        boolean ok = forbidden ? !pairExists : pairExists;
        return new Check("assert.childRule", ok,
                parent + ">" + child + (forbidden ? " 不应出现" : " 应出现")
                        + "，父级存在=" + (parents > 0) + "，实际=" + pairExists);
    }

    /**
     * 摊平检测：{@code child} 直接挂在 {@code parent} 下即为摊平。
     * <p>
     * 与 {@code childRule} 的区别：这条专门抓「本该嵌套两层，却被平铺成一层」，
     * 是模型最典型的结构错误（G05 标签页、G08 排行都栽在这）。
     */
    private static Check forbidFlat(JsonNode check, SchemaFacts facts) {
        String parent = check.path("parent").asText("");
        String child = check.path("child").asText("");
        boolean flat = facts.childPairs().contains(parent + ">" + child);
        return new Check("assert.forbidFlat", !flat,
                flat ? "检测到摊平: " + parent + ">" + child : "未摊平");
    }

    private static Check minColumns(JsonNode check, SchemaFacts facts) {
        int min = check.path("min").asInt(1);
        return new Check("assert.minColumns", facts.columnCount() >= min,
                facts.columnCount() + " >= " + min);
    }

    private static Check maxColumns(JsonNode check, SchemaFacts facts) {
        int max = check.path("max").asInt(99);
        return new Check("assert.maxColumns", facts.columnCount() <= max,
                facts.columnCount() + " <= " + max);
    }

    private static Check seriesType(JsonNode check, SchemaFacts facts, boolean required) {
        List<String> types = strings(check.get("types"));
        List<String> hit = facts.seriesTypes().stream().filter(types::contains).toList();
        boolean ok = required ? !hit.isEmpty() : hit.isEmpty();
        return new Check(required ? "assert.hasSeriesType" : "assert.forbidSeriesType", ok,
                (required ? "出现 " : "不该出现 ") + (hit.isEmpty() ? "无" : String.join(",", hit)));
    }

    /**
     * 数据绑定断言。
     * <p>
     * 只看"有没有绑到来源"，不看"绑的是哪个"——具体资源名不进判据。
     * {@code scope=dataComponents} 时要求每个数据组件都有来源；
     * 不传 scope 时要求至少一个。
     */
    private static Check hasBinding(JsonNode check, SchemaFacts facts) {
        String scope = check.path("scope").asText("");
        boolean all = "dataComponents".equals(scope);
        boolean ok = all
                ? facts.dataComponents() == 0 || facts.boundDataComponents() == facts.dataComponents()
                : facts.boundDataComponents() > 0;
        return new Check("assert.hasBinding", ok,
                facts.boundDataComponents() + "/" + facts.dataComponents() + " 个数据组件有来源"
                        + (facts.dataComponents() == 0 ? "（无数据组件，视为通过）" : ""));
    }

    private static Check minSelectOptions(JsonNode check, SchemaFacts facts) {
        int min = check.path("min").asInt(1);
        return new Check("assert.minSelectOptions", facts.selectWithOptions() >= min,
                facts.selectWithOptions() + " 个下拉带选项来源 >= " + min);
    }

    private static List<String> strings(JsonNode node) {
        List<String> result = new ArrayList<>();
        if (node != null && node.isArray()) {
            for (JsonNode item : node) {
                String text = item.asText("");
                if (!text.isBlank()) {
                    result.add(text);
                }
            }
        }
        return result;
    }

    // ------------------------------------------------- 资源类动词（2026-11 迁入时补齐）
    //
    // 这一组补的是原来只在 JS evaluate() 里实现、Java 侧没有对应动词的断言。
    // 判据库里已经有它们在用（requiredApis / requiredDataSources / requiredDicts /
    // requiredVariables / requiredFields / maxChartGrids / requiredStyles），
    // 缺了就只能靠脚本判定，等于两套实现。

    /** 页面声明过包含某段子串的接口地址（{@code schema.apis[*].url}） */
    private static Check apiContains(JsonNode check, SchemaFacts facts) {
        String contains = check.path("urlContains").asText("");
        boolean ok = facts.apiUrls().stream().anyMatch(url -> url.contains(contains));
        return new Check("assert.apiContains", ok,
                contains.isBlank() ? "urlContains 为空" : (ok ? "命中" : "未命中") + "：" + contains);
    }

    /**
     * 引用到某个数据源 code。
     * <p>
     * 刻意不区分"元素 config.api.dataSourceCode"还是"apis[].dataSourceCode"：
     * 两种写法在历史页面里都存在，判据只关心"这个数据源被用上了"。
     */
    private static Check hasResource(JsonNode check, SchemaFacts facts) {
        String code = check.path("code").asText("");
        boolean ok = facts.dataSourceCodes().contains(code);
        return new Check("assert.hasDataSource", ok, code);
    }

    private static Check hasDict(JsonNode check, SchemaFacts facts) {
        String dictType = check.path("dictType").asText("");
        boolean ok = facts.dictTypes().contains(dictType);
        return new Check("assert.hasDict", ok, dictType);
    }

    private static Check hasVariable(JsonNode check, SchemaFacts facts) {
        String code = check.path("code").asText("");
        boolean ok = facts.variableCodes().contains(code);
        return new Check("assert.hasVariable", ok, code);
    }

    private static Check hasField(JsonNode check, SchemaFacts facts) {
        String field = check.path("field").asText("");
        boolean ok = facts.mentionsField(field);
        return new Check("assert.hasField", ok, field);
    }

    private static Check maxChartGrids(JsonNode check, SchemaFacts facts) {
        int max = check.path("max").asInt(99);
        return new Check("assert.maxChartGrids", facts.chartGrids() <= max,
                facts.chartGrids() + " <= " + max);
    }

    private static Check hasStyleKey(JsonNode check, SchemaFacts facts) {
        String key = check.path("key").asText("");
        boolean ok = facts.styleKeys().contains(key);
        return new Check("assert.hasStyleKey", ok, key);
    }

    /**
     * 页面没有编造平台不存在的接口。
     * <p>
     * 两种事实来源，按优先级：
     * <ol>
     *   <li>{@code urlPrefixes}（判据里的参数）—— 历史脚本把 {@code /api/newEnergyShaanxi/}
     *       硬编码在代码里，搬进判据后换模块不用改代码；</li>
     *   <li>{@link SchemaFacts#knownApiSnippets()}（从 free-page 资源清单注入）——
     *       更准确，但依赖跨服务调用。</li>
     * </ol>
     * 两者都没有时**判通过**：拿不到清单不等于页面有错，
     * 否则资源服务抖一下整批评测全红，人就会开始忽略红色。
     */
    private static Check forbidInventedApis(JsonNode check, SchemaFacts facts) {
        List<String> prefixes = strings(check.get("urlPrefixes"));
        if (!prefixes.isEmpty()) {
            List<String> invented = facts.apiUrls().stream()
                    .filter(url -> prefixes.stream().noneMatch(url::startsWith))
                    .toList();
            return new Check("assert.forbidInventedApis", invented.isEmpty(),
                    invented.isEmpty() ? "未编造" : "疑似编造：" + String.join(",", invented));
        }
        var known = facts.knownApiSnippets();
        if (known.isEmpty()) {
            return new Check("assert.forbidInventedApis", true, "未提供平台接口清单，跳过");
        }
        List<String> invented = facts.apiUrls().stream()
                .filter(url -> known.stream().noneMatch(url::contains))
                .toList();
        return new Check("assert.forbidInventedApis", invented.isEmpty(),
                invented.isEmpty() ? "未编造" : "疑似编造：" + String.join(",", invented));
    }

    /** 动词白名单，供保存规则时校验（页面/接口用，避免拼错静默生效） */
    public static Set<String> verbs() {
        return Set.of(
                "assert.hasType", "assert.forbidType",
                "assert.minTypeCount", "assert.maxTypeCount",
                "assert.childRule", "assert.forbidFlat",
                "assert.minColumns", "assert.maxColumns",
                "assert.hasSeriesType", "assert.forbidSeriesType",
                "assert.hasBinding", "assert.minSelectOptions",
                "assert.apiContains", "assert.hasDataSource", "assert.hasDict",
                "assert.hasVariable", "assert.hasField", "assert.maxChartGrids",
                "assert.hasStyleKey", "assert.forbidInventedApis");
    }
}
