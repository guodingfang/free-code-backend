package com.free.ai.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.validation.ValidationIssue;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 把校验问题压成「错误码 | 组件类型 | 属性路径」签名。
 * <p>
 * <b>为什么需要它</b>：{@code AiGenMetric.issuePaths} 只存了
 * {@code "PROP_TYPE /elementsMap/el_3/config/props/grids"} —— 有 id 没有类型。
 * 而 id 是模型每次随机生成的（{@code el_3} 下一次可能叫 {@code card_a1}），
 * 于是"最近哪个组件哪个属性总出错"这条聚合永远做不出来：
 * 同一个属性在库里表现为几百个不同的路径，无法聚簇，也就无法变成一条可复用的规则。
 * <p>
 * 这里把 {@code elementId} 换成 {@code elementsMap[id].type}、把路径前缀去掉，
 * 得到 {@code "PROP_TYPE|ChartPro|config.props.grids"}。它跨生成稳定，
 * 是规则挖掘（{@code ai_gen_lessons}）的唯一原料。
 * <p>
 * <b>为什么只收这两类码</b>：{@code PROP_TYPE} / {@code UNKNOWN_PROP} 的期望值可以从
 * 组件契约精确导出（"grids 必须是 array"），因此自动学出来的规则是**可验证对错**的。
 * 结构类（{@code SCHEMA_SHAPE} / {@code CHILD_TYPE}）的失败原因是多因的，自动写出的
 * 规则往往是复述 system.md，收益接近于零；需求类更是只能人来判断。这条边界是刻意的，
 * 不是遗漏 —— 放宽它等于允许机器自动改写所有生成行为。
 */
public final class IssueSignatures {

    /** 单条埋点最多存多少个签名；与 {@code AiGenMetric} 的轻量定位一致 */
    private static final int MAX = 20;

    /** 只收「期望值可由契约精确判定」的两类码 */
    private static final Set<String> TRACKED = Set.of("PROP_TYPE", "UNKNOWN_PROP");

    /** 元素 id 在路径里的两种前缀：{@code /elementsMap/<id>/} 与 {@code /elements/<index>/} */
    private static final String ELEMENTS_MAP_PREFIX = "/elementsMap/";
    private static final String ELEMENTS_PREFIX = "/elements/";

    private IssueSignatures() {
    }

    /**
     * 由 schema 与校验结果产出签名列表（去重、保序、截断）。
     *
     * @param schema   本次生成的 PageSchema；可为 {@code null}（此时类型退化为 {@code "?"}，
     *                 仍然记签名 —— 宁可类型未知，也不要丢掉一条样本）
     * @param groups   若干组问题（errors 与 warnings 各传一组）
     */
    @SafeVarargs
    public static List<String> of(JsonNode schema, List<ValidationIssue>... groups) {
        Set<String> out = new LinkedHashSet<>();
        for (List<ValidationIssue> group : groups) {
            if (group == null) {
                continue;
            }
            for (ValidationIssue issue : group) {
                if (out.size() >= MAX) {
                    return List.copyOf(out);
                }
                String signature = of(schema, issue);
                if (signature != null) {
                    out.add(signature);
                }
            }
        }
        return List.copyOf(out);
    }

    /** 单条问题的签名；不可归类的返回 {@code null} */
    public static String of(JsonNode schema, ValidationIssue issue) {
        if (issue == null || issue.getCode() == null) {
            return null;
        }
        String code = issue.getCode().trim();
        if (!TRACKED.contains(code)) {
            return null;
        }
        String path = issue.getPath();
        if (path == null || path.isBlank()) {
            return null;
        }
        String elementId = issue.getElementId() != null && !issue.getElementId().isBlank()
                ? issue.getElementId()
                : elementIdOf(path);
        String type = elementType(schema, elementId);
        String propPath = normalizePath(path);
        return code + "|" + type + "|" + propPath;
    }

    /**
     * 把 {@code /elementsMap/el_3/config/props/grids} 归一成 {@code config.props.grids}。
     * <p>
     * 保留 {@code config.props} 前缀而不是只留属性名：同一个属性名在
     * {@code props} 与 {@code config.props} 两个位置语义不同，合并会造出错误规则。
     */
    static String normalizePath(String path) {
        String relative = path;
        if (relative.startsWith(ELEMENTS_MAP_PREFIX)) {
            int slash = relative.indexOf('/', ELEMENTS_MAP_PREFIX.length());
            relative = slash < 0 ? "" : relative.substring(slash);
        } else if (relative.startsWith(ELEMENTS_PREFIX)) {
            int slash = relative.indexOf('/', ELEMENTS_PREFIX.length());
            relative = slash < 0 ? "" : relative.substring(slash);
        }
        if (relative.startsWith("/")) {
            relative = relative.substring(1);
        }
        if (relative.isBlank()) {
            // 问题落在元素本身而不是某个属性上：用 "-" 明确表示"无属性路径"，
            // 避免与"路径解析失败"混淆（后者返回 null，不记录）。
            return "-";
        }
        return relative.replace('/', '.');
    }

    /** 从 {@code /elementsMap/<id>/...} 里取 id；取不到返回 {@code null} */
    static String elementIdOf(String path) {
        if (path == null || !path.startsWith(ELEMENTS_MAP_PREFIX)) {
            return null;
        }
        int start = ELEMENTS_MAP_PREFIX.length();
        int end = path.indexOf('/', start);
        if (end <= start) {
            return null;
        }
        return path.substring(start, end);
    }

    /** 元素类型；查不到返回 {@code "?"}（不丢样本） */
    static String elementType(JsonNode schema, String elementId) {
        if (schema == null || !schema.isObject()) {
            return "?";
        }
        if (elementId != null && !elementId.isBlank()) {
            String direct = text(schema.path("elementsMap").path(elementId).path("type"));
            if (direct != null) {
                return direct;
            }
            String fromTree = findByElementId(schema.path("elements"), elementId);
            if (fromTree != null) {
                return fromTree;
            }
        }
        return "?";
    }

    /** elements 数组里按 id 找 type（某些 schema 只维护 elements 不维护 elementsMap） */
    private static String findByElementId(JsonNode elements, String elementId) {
        if (elements == null || !elements.isArray()) {
            return null;
        }
        for (JsonNode element : elements) {
            if (element == null || !element.isObject()) {
                continue;
            }
            if (elementId.equals(element.path("id").asText(null))) {
                String type = text(element.path("type"));
                if (type != null) {
                    return type;
                }
            }
            String nested = findByElementId(element.path("elements"), elementId);
            if (nested != null) {
                return nested;
            }
        }
        return null;
    }

    private static String text(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        String value = node.asText("");
        return value.isBlank() ? null : value;
    }
}
