package com.free.common.schema;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 从「AI 初稿 vs 人最终保存版」派生 expect 断言。
 * <p>
 * <b>这是全案最关键的一段代码，也是最该被单测穷举的一段。</b>
 *
 * <h3>为什么不能让 LLM 参与派生</h3>
 * 断言必须可复现、可 review、可单测。同一份数据两次跑出不同断言的评测是不可信的。
 * 所以这里是纯确定性代码：{@link SchemaFacts} 提事实 → {@link SchemaDiff} 算差分 →
 * 本类按固定规则套出 expect。
 *
 * <h3>观测值 ≠ 要求值（这是最容易搞错的一点）</h3>
 * 手写题时 {@code minDataCards: 3} 意思是"我要求至少 3 个"。
 * 而从样本派生时你只看过**一次**：观测到 3 个可能是需求要求的，也可能只是这个人恰好放了 3 个。
 * 所以派生分三类：
 * <table border="1">
 *   <tr><th>类别</th><th>来源</th><th>能不能自动派生</th></tr>
 *   <tr><td>存在性</td><td>最终版里有 TablePro</td><td>✅ 需求没提，人不会平白加上</td></tr>
 *   <tr><td><b>负向（人删了）</b></td><td><b>diff.typesRemoved</b></td><td>✅ <b>"不该有什么"的唯一来源</b></td></tr>
 *   <tr><td>负向（只是没有）</td><td>最终版里没有 Button</td><td>❌ 可能只是这次没提</td></tr>
 *   <tr><td>数量下限</td><td>观测到 3 个指标卡</td><td>⚠️ 标「需人确认」</td></tr>
 * </table>
 */
public final class ExpectDeriver {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 一条派生结果 */
    public record Derived(
            /** expect 本体 */
            ObjectNode expect,
            /** 每条断言的人话解释，键与 expect 一一对应 */
            ObjectNode notes,
            /**
             * 需要人确认的键：数量类断言落在这里。
             * <p>
             * 它们会被写进 expect（否则人得从头填），但界面上要标出来 ——
             * "观测到 3 个"和"要求 3 个"是两件事。
             */
            List<String> needsConfirm,
            /** 派生没做成的部分及原因，给人看 */
            List<String> gaps) {
    }

    private ExpectDeriver() {
    }

    /**
     * 从一对样本派生 expect。
     *
     * @param finalFacts 人最终保存版的事实（必需）
     * @param diff       差分（可空：手搭页面没有初稿就没有 diff，只能派生正向断言）
     */
    public static Derived derive(SchemaFacts finalFacts, SchemaDiff diff) {
        ObjectNode expect = MAPPER.createObjectNode();
        ObjectNode notes = MAPPER.createObjectNode();
        List<String> needsConfirm = new ArrayList<>();
        List<String> gaps = new ArrayList<>();

        if (finalFacts == null) {
            gaps.add("没有最终版事实，无法派生任何断言");
            return new Derived(expect, notes, needsConfirm, gaps);
        }
        boolean hasDiff = diff != null && !diff.isEmpty();

        // ---- 1. 组件：等价组优先，单例组件单独要求
        Set<String> types = finalFacts.types();
        Map<String, List<String>> groups = ComponentGroups.groupsPresent(finalFacts);
        List<String> groupNotes = new ArrayList<>();
        List<String> groupsJson = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : groups.entrySet()) {
            ArrayNode one = MAPPER.createArrayNode();
            entry.getValue().forEach(one::add);
            groupsJson.add(one.toString());
            groupNotes.add(label(entry.getKey()) + "（" + entry.getValue().get(0) + " 等同族）");
        }
        if (!groupsJson.isEmpty()) {
            ArrayNode any = MAPPER.createArrayNode();
            groups.forEach((name, members) -> {
                ArrayNode one = MAPPER.createArrayNode();
                members.forEach(one::add);
                any.add(one);
            });
            expect.set("requiredAnyTypes", any);
            notes.put("requiredAnyTypes",
                    "最终版包含 " + String.join("、", groupNotes)
                            + "；用等价组表达，不绑死具体组件名");
        }

        // 单例组件（不属于任何等价组的）直接要求
        List<String> singletons = new ArrayList<>();
        for (String type : types) {
            if (!ComponentGroups.isGrouped(type)) {
                singletons.add(type);
            }
        }
        if (!singletons.isEmpty()) {
            ArrayNode required = MAPPER.createArrayNode();
            singletons.forEach(required::add);
            expect.set("requiredTypes", required);
            notes.put("requiredTypes", "最终版包含这些组件（都是单实现组件，不存在等价写法）");
        }

        // ---- 2. 负向：人删掉的东西 —— 这是 diff 最有价值的产出
        if (hasDiff && !diff.typesRemoved().isEmpty()) {
            ArrayNode forbidden = MAPPER.createArrayNode();
            diff.typesRemoved().forEach(forbidden::add);
            expect.set("forbiddenTypes", forbidden);
            notes.put("forbiddenTypes",
                    "AI 初稿里有 " + String.join("、", diff.typesRemoved())
                            + "，人在最终版里全部删除 → 这个场景不需要它");
        }

        // ---- 3. 图表系列
        if (!finalFacts.seriesTypes().isEmpty()) {
            ArrayNode series = MAPPER.createArrayNode();
            finalFacts.seriesTypes().forEach(series::add);
            expect.set("requiredSeriesTypes", series);
            notes.put("requiredSeriesTypes",
                    "最终版的图表系列为 " + String.join("/", finalFacts.seriesTypes()));
        }
        if (hasDiff && !diff.seriesRemoved().isEmpty()) {
            ArrayNode forbiddenSeries = MAPPER.createArrayNode();
            diff.seriesRemoved().forEach(forbiddenSeries::add);
            expect.set("forbiddenSeriesTypes", forbiddenSeries);
            notes.put("forbiddenSeriesTypes",
                    "AI 初稿用了 " + String.join("/", diff.seriesRemoved())
                            + " 这类系列，人换掉了 → 不要用它");
        }

        // ---- 4. 父子结构
        if (!finalFacts.childPairs().isEmpty()) {
            ArrayNode childRules = MAPPER.createArrayNode();
            for (String pair : finalFacts.childPairs()) {
                int at = pair.indexOf('>');
                if (at <= 0) {
                    continue;
                }
                ObjectNode rule = MAPPER.createObjectNode();
                rule.put("parentType", pair.substring(0, at));
                rule.put("childType", pair.substring(at + 1));
                childRules.add(rule);
            }
            if (!childRules.isEmpty()) {
                expect.set("childRules", childRules);
                notes.put("childRules", "最终版的父子嵌套关系（子元素要放进正确的父级）");
            }
        }

        // ---- 5. 资源引用
        if (!finalFacts.apiUrls().isEmpty()) {
            ArrayNode apis = MAPPER.createArrayNode();
            for (String url : finalFacts.apiUrls()) {
                ObjectNode one = MAPPER.createObjectNode();
                // 只取路径末段：模块前缀在换环境后会变，写全等于把环境绑进题里
                one.put("urlContains", lastSegment(url));
                apis.add(one);
            }
            expect.set("requiredApis", apis);
            notes.put("requiredApis",
                    "最终版引用的接口是 " + String.join("、", finalFacts.apiUrls()));
        }
        if (!finalFacts.dataSourceCodes().isEmpty()) {
            ArrayNode ds = MAPPER.createArrayNode();
            finalFacts.dataSourceCodes().forEach(ds::add);
            expect.set("requiredDataSources", ds);
            notes.put("requiredDataSources",
                    "最终版引用的数据源：" + String.join("、", finalFacts.dataSourceCodes()));
        }
        if (!finalFacts.dictTypes().isEmpty()) {
            ArrayNode dicts = MAPPER.createArrayNode();
            finalFacts.dictTypes().forEach(dicts::add);
            expect.set("requiredDicts", dicts);
            notes.put("requiredDicts",
                    "最终版引用的字典：" + String.join("、", finalFacts.dictTypes()));
        }
        if (!finalFacts.declaredVariableCodes().isEmpty()) {
            ArrayNode vars = MAPPER.createArrayNode();
            finalFacts.declaredVariableCodes().forEach(vars::add);
            expect.set("requiredVariables", vars);
            notes.put("requiredVariables",
                    "最终版声明的变量：" + String.join("、", finalFacts.declaredVariableCodes()));
        }

        // ---- 6. 数量类：**标「需人确认」**
        // 观测到的数量可能是巧合 —— 这个人恰好放了 3 个，不代表需求要求 3 个。
        if (finalFacts.dataCardCount() > 0) {
            expect.put("minDataCards", finalFacts.dataCardCount());
            notes.put("minDataCards",
                    "最终版有 " + finalFacts.dataCardCount() + " 个指标卡（需确认是否要求这么多）");
            needsConfirm.add("minDataCards");
        }
        // 人**删过**指标卡时才给上限，与 maxChartGrids 同一原则：
        // 样本恰好 1 个不代表只许 1 个，只有"人主动减掉"才是要求。
        // （实测踩到：AI 初稿 21 个元素、人删掉 1 个指标卡，原实现什么上限都不派生，
        //   "人做过减法"这个最强信号被浪费掉，题只能测"至少有几个"。）
        if (hasDiff && diff.dataCardDelta() < 0) {
            int remaining = finalFacts.dataCardCount();
            expect.put("maxDataCards", remaining);
            notes.put("maxDataCards",
                    "人在最终版里删掉了 " + (-diff.dataCardDelta()) + " 个指标卡，只留 "
                            + remaining + " 个（需确认是否作为上限）");
            needsConfirm.add("maxDataCards");
        }
        if (finalFacts.tableProColumnCount() > 0) {
            int columns = finalFacts.tableProColumnCount();
            expect.put("minTableColumns", columns);
            notes.put("minTableColumns",
                    "最终版表格 " + columns + " 列（需确认是否要求这么多列）");
            needsConfirm.add("minTableColumns");
        }
        // 人删过列同理：那是"这些列不需要"的直接证据
        if (hasDiff && diff.columnDelta() < 0) {
            int columns = finalFacts.tableProColumnCount();
            expect.put("maxTableColumns", columns);
            notes.put("maxTableColumns",
                    "人在最终版里删掉了 " + (-diff.columnDelta()) + " 列表格列，只留 "
                            + columns + " 列（需确认是否作为上限）");
            needsConfirm.add("maxTableColumns");
        }
        if (finalFacts.chartGrids() > 0) {
            // 上限只在人**删过**网格时才给：样本恰好 1 个网格不代表只许 1 个
            if (hasDiff && diff.chartGridDelta() < 0) {
                expect.put("maxChartGrids", finalFacts.chartGrids());
                notes.put("maxChartGrids",
                        "人在最终版里删掉了 " + (-diff.chartGridDelta())
                                + " 个图表网格，只留 " + finalFacts.chartGrids()
                                + " 个（需确认是否作为上限）");
                needsConfirm.add("maxChartGrids");
            } else {
                gaps.add("已观测到 " + finalFacts.chartGrids()
                        + " 个图表网格，但人没有删除动作 → 没有派生 maxChartGrids 上限"
                        + "（样本恰好 1 个不代表只许 1 个）");
            }
        }

        // ---- 7. 固定项
        expect.put("maxErrors", 0);
        notes.put("maxErrors", "结构校验必须零错误");
        expect.put("forbidInventedApis", true);
        notes.put("forbidInventedApis", "只能引用平台真实存在的接口");

        // ---- 8. 明确告知不能派生的部分
        gaps.add("capabilities 不自动派生：它已退役，被 requiredAnyTypes 等价组取代");
        if (hasDiff && !diff.typesAdded().isEmpty()) {
            // 人补上的组件已经在 requiredTypes / requiredAnyTypes 里了，
            // 这里只是提醒：这些是"人主动加的"，比"恰好有"更可信
            gaps.add("人主动补上了 " + String.join("、", diff.typesAdded())
                    + " —— 这类组件的存在性比其它更可信");
        }
        if (!hasDiff) {
            gaps.add("没有 AI 初稿（手搭页面）：无法派生任何 negative 断言"
                    + "（forbiddenTypes / forbiddenSeriesTypes）");
        }

        return new Derived(expect, notes, needsConfirm, gaps);
    }

    /** 组名 → 人话 */
    private static String label(String groupName) {
        return switch (groupName) {
            case "charts" -> "图表";
            case "tables" -> "表格";
            case "metrics" -> "指标卡";
            case "forms" -> "筛选表单";
            default -> groupName;
        };
    }

    /**
     * 取 URL 最后一段作为匹配片段（去掉 query 与尾斜杠）。
     * <p>
     * 只取末段是刻意的：完整 URL 里带模块前缀（{@code /api/newEnergyShaanxi/...}），
     * 而模块前缀在换环境 / 改模块后会变 —— 写全等于把环境绑进题里，题就永久失效了。
     * <p>
     * 尾斜杠必须先剥掉：{@code /a/b/} 的 {@code lastIndexOf('/')} 落在末尾，
     * 不剥的话会返回整条路径而不是 {@code b}（实测踩过）。
     */
    static String lastSegment(String url) {
        if (url == null) {
            return "";
        }
        String path = url;
        int query = path.indexOf('?');
        if (query >= 0) {
            path = path.substring(0, query);
        }
        int hash = path.indexOf('#');
        if (hash >= 0) {
            path = path.substring(0, hash);
        }
        while (path.endsWith("/") && path.length() > 1) {
            path = path.substring(0, path.length() - 1);
        }
        int slash = path.lastIndexOf('/');
        String last = slash >= 0 ? path.substring(slash + 1) : path;
        return last.isBlank() ? path : last;
    }

    /** 供候选去重：把 expect 里"决定性"的部分摘出来做签名 */
    public static String signature(ObjectNode expect) {
        Set<String> parts = new LinkedHashSet<>();
        for (String key : List.of("requiredAnyTypes", "requiredTypes", "forbiddenTypes",
                "requiredSeriesTypes", "forbiddenSeriesTypes")) {
            if (expect.hasNonNull(key)) {
                parts.add(key + "=" + expect.get(key).toString());
            }
        }
        return String.join("|", parts);
    }

    /** 派生结果 → 便于落库的 Map */
    public Map<String, Object> toMap(Derived derived) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("expect", derived.expect());
        map.put("notes", derived.notes());
        map.put("needsConfirm", derived.needsConfirm());
        map.put("gaps", derived.gaps());
        return map;
    }
}
