package com.free.eval.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.common.schema.SchemaFacts;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 把用例的 {@code expect} 块翻译成「动词检查」。
 * <p>
 * 为什么需要这一层：历史用例用的是 {@code requiredTypes / forbiddenTypes / requiredApis ...}
 * 这套声明式字段，而能力规则用的是「动词 + 参数」。两套模型表达的是同一批断言，
 * 但直接让执行器认识 25 个 expect 字段，等于把判定逻辑又写死一遍。
 * <p>
 * 翻译之后：
 * <ul>
 *   <li>判定只有一处实现（{@link CapabilityRuleEngine} 的动词）；</li>
 *   <li>老用例不用改就能跑，新规则也能跑，两者走同一条路径；</li>
 *   <li>检查项的名字沿用历史格式（{@code type:X} / {@code ds:code} …），
 *       所以看板、归因、前后对比都不需要改。</li>
 * </ul>
 * <p>
 * ⚠️ 有几处刻意沿用**历史口径**而不是"更合理"的口径，因为迁移阶段的首要目标是
 * 「同一份输入得出同一个结论」。例如 {@code minDataCards} 只数 DataCard（不含 MetricCard）、
 * {@code minSelectOptions} 只认 Select 且不认静态 dataList。要放宽是另一个决定，
 * 需要有证据、单独提交，而不是混在搬家这件事里悄悄改掉。
 */
public final class ExpectAssertions {

    /** 一条已翻译的断言：对外的名字 + 交给动词引擎的 check 定义 */
    public record NamedCheck(String name, ObjectNode check) {
    }

    private ExpectAssertions() {
    }

    /**
     * 翻译 {@code expect} 里的**结构类**断言。
     * <p>
     * 不含运行时事实（parseOk / validated / errors / warnings / truncated / applySmoke）——
     * 那些不来自 schema，由评测服务在拿到生成结果后单独判定。
     *
     * @param expect         用例的 expect 块
     * @param apiUrlPrefixes 允许的接口前缀（原脚本里硬编码 {@code /api/newEnergyShaanxi/}，
     *                       现在由判据提供，避免把业务域写死在代码里）
     */
    public static List<NamedCheck> translate(JsonNode expect, List<String> apiUrlPrefixes) {
        List<NamedCheck> result = new ArrayList<>();
        if (expect == null || !expect.isObject()) {
            return result;
        }

        // ---- 组件类型 ----
        for (JsonNode node : array(expect.get("requiredTypes"))) {
            String type = node.asText("");
            result.add(new NamedCheck("type:" + type,
                    checkWithArray("assert.hasType", "types", List.of(type))));
        }
        for (JsonNode node : array(expect.get("requiredAnyTypes"))) {
            List<String> group = texts(node);
            // 组名沿用历史格式：a|b
            result.add(new NamedCheck("anyType:" + String.join("|", group),
                    checkWithArray("assert.hasType", "types", group)));
        }
        for (JsonNode node : array(expect.get("forbiddenTypes"))) {
            String type = node.asText("");
            result.add(new NamedCheck("forbidden:" + type,
                    checkWithArray("assert.forbidType", "types", List.of(type))));
        }

        // ---- 数量类 ----
        if (expect.hasNonNull("minDataCards")) {
            ObjectNode check = check("assert.minTypeCount");
            check.putArray("types").add("DataCard");
            check.put("min", expect.get("minDataCards").asInt());
            result.add(new NamedCheck("minDataCards", check));
        }
        if (expect.hasNonNull("maxDataCards")) {
            ObjectNode check = check("assert.maxTypeCount");
            check.putArray("types").add("DataCard");
            check.put("max", expect.get("maxDataCards").asInt());
            result.add(new NamedCheck("maxDataCards", check));
        }
        if (expect.hasNonNull("minTableColumns")) {
            result.add(new NamedCheck("minTableColumns",
                    check("assert.minColumns").put("min", expect.get("minTableColumns").asInt())));
        }
        if (expect.hasNonNull("maxTableColumns")) {
            result.add(new NamedCheck("maxTableColumns",
                    check("assert.maxColumns").put("max", expect.get("maxTableColumns").asInt())));
        }
        if (expect.hasNonNull("minSelectOptions")) {
            result.add(new NamedCheck("minSelectOptions",
                    check("assert.minSelectOptions").put("min", expect.get("minSelectOptions").asInt())));
        }
        if (expect.hasNonNull("maxChartGrids")) {
            result.add(new NamedCheck("maxChartGrids",
                    check("assert.maxChartGrids").put("max", expect.get("maxChartGrids").asInt())));
        }

        // ---- 资源类 ----
        for (JsonNode node : array(expect.get("requiredApis"))) {
            String contains = node.path("urlContains").asText("");
            if (!contains.isBlank()) {
                result.add(new NamedCheck("api:" + contains,
                        check("assert.apiContains").put("urlContains", contains)));
            }
        }
        for (JsonNode node : array(expect.get("requiredDataSources"))) {
            String code = node.asText("");
            result.add(new NamedCheck("ds:" + code, check("assert.hasDataSource").put("code", code)));
        }
        for (JsonNode node : array(expect.get("requiredDicts"))) {
            String dict = node.asText("");
            result.add(new NamedCheck("dict:" + dict, check("assert.hasDict").put("dictType", dict)));
        }
        for (JsonNode node : array(expect.get("requiredVariables"))) {
            String variable = node.asText("");
            result.add(new NamedCheck("var:" + variable,
                    check("assert.hasVariable").put("code", variable)));
        }
        for (JsonNode node : array(expect.get("requiredFields"))) {
            String field = node.asText("");
            result.add(new NamedCheck("field:" + field, check("assert.hasField").put("field", field)));
        }
        if (expect.has("requiredStyleKeys") && expect.get("requiredStyleKeys").isArray()) {
            for (JsonNode node : expect.get("requiredStyleKeys")) {
                String key = node.asText("");
                result.add(new NamedCheck("style:" + key,
                        check("assert.hasStyleKey").put("key", key)));
            }
        }

        // ---- 图表系列 ----
        for (JsonNode node : array(expect.get("requiredSeriesTypes"))) {
            String type = node.asText("");
            result.add(new NamedCheck("series:" + type,
                    checkWithArray("assert.hasSeriesType", "types", List.of(type))));
        }
        for (JsonNode node : array(expect.get("forbiddenSeriesTypes"))) {
            String type = node.asText("");
            result.add(new NamedCheck("forbiddenSeries:" + type,
                    checkWithArray("assert.forbidSeriesType", "types", List.of(type))));
        }

        // ---- 父子结构 ----
        for (JsonNode rule : array(expect.get("childRules"))) {
            String parent = rule.path("parentType").asText("");
            String child = rule.path("childType").asText("");
            boolean forbidden = rule.path("forbidden").asBoolean(false);
            String name = "child:" + parent + ">" + child + (forbidden ? "!=forbidden" : "");
            ObjectNode check = forbidden
                    ? check("assert.forbidFlat").put("parent", parent).put("child", child)
                    : check("assert.childRule").put("parent", parent).put("child", child);
            result.add(new NamedCheck(name, check));
        }

        // ---- 编造接口 ----
        if (expect.path("forbidInventedApis").asBoolean(false)) {
            ObjectNode check = check("assert.forbidInventedApis");
            if (apiUrlPrefixes != null && !apiUrlPrefixes.isEmpty()) {
                apiUrlPrefixes.forEach(check.putArray("urlPrefixes")::add);
            }
            result.add(new NamedCheck("forbidInventedApis", check));
        }

        return result;
    }

    private static ObjectNode check(String verb) {
        return JsonNodeFactory.instance.objectNode().put("verb", verb);
    }

    /** 构造「动词 + 一个字符串数组参数」的检查（putArray 返回的是 ArrayNode，不能直接链式回 ObjectNode） */
    private static ObjectNode checkWithArray(String verb, String field, List<String> values) {
        ObjectNode check = check(verb);
        var array = check.putArray(field);
        values.forEach(array::add);
        return check;
    }

    private static JsonNode array(JsonNode node) {
        return node != null && node.isArray() ? node : JsonNodeFactory.instance.arrayNode();
    }

    private static List<String> texts(JsonNode node) {
        List<String> values = new ArrayList<>();
        for (JsonNode item : array(node)) {
            String text = item.asText("");
            if (!text.isBlank()) {
                values.add(text);
            }
        }
        return values;
    }

    // ---------------------------------------------------------------- 无条件的两个断言
    //
    // 历史脚本里 hasDataSource / dataBinding 不是来自 expect，而是**每条都算**。
    // 它们的语义是"页面是不是空壳"，与用例无关，所以保留为无条件检查。

    public static final String HAS_DATA_SOURCE = "hasDataSource";
    public static final String DATA_BINDING = "dataBinding";

    /** 有数据组件时，至少要有一个真绑了来源（否则用户打开是空壳） */
    public static CapabilityRuleEngine.Check hasDataSource(SchemaFacts facts) {
        boolean ok = facts.dataComponents() == 0 || facts.boundDataComponents() > 0;
        String detail = facts.dataComponents() == 0
                ? "无数据组件（静态页）"
                : facts.boundDataComponents() + "/" + facts.dataComponents() + " 个数据组件有数据来源";
        return new CapabilityRuleEngine.Check("assert.hasBinding", ok, detail);
    }

    /** 每个数据组件都有来源（无数据组件时不输出这一行，与历史一致） */
    public static CapabilityRuleEngine.Check dataBinding(SchemaFacts facts) {
        boolean ok = facts.boundDataComponents() == facts.dataComponents();
        return new CapabilityRuleEngine.Check("assert.hasBinding", ok,
                facts.boundDataComponents() + "/" + facts.dataComponents() + " 个数据组件有来源");
    }

    /** 判据里声明的"数据组件类型" */
    public static Set<String> defaultDataComponentTypes() {
        return Set.of("DataCard", "MetricCard", "ChartPro", "BarChart", "ColumnChart",
                "LineChart", "PieChart", "TablePro", "Table", "List");
    }
}
