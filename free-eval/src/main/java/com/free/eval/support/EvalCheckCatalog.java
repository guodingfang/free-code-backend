package com.free.eval.support;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 评测检查项字典：把内部检查码翻译成人能看懂的原因。
 * <p>
 * 这些检查码已经被历史 run 固化在 {@code ai_eval_runs.payloadJson.cases[].failedHardChecks}
 * 里，前端不可能靠发版覆盖历史数据。所以字典放在后端，随接口下发；新增检查码时只改这里。
 * <p>
 * 分类（{@code category}）决定「能不能评估页面质量」：
 * <ul>
 *   <li>{@code generation} / {@code parse}：模型没有产出可用的 PageSchema，页面质量无从评估；</li>
 *   <li>{@code structure}：页面结构校验失败；</li>
 *   <li>{@code data}：页面结构合法但数据来源不完整；</li>
 *   <li>{@code apply}：真渲染 / 应用阶段失败。</li>
 * </ul>
 */
public final class EvalCheckCatalog {

    /** 没产出可用页面的检查组（生成阶段 + 解析阶段）；用它们算"可评估用例数" */
    private static final Set<String> GENERATION_HARD = Set.of("sse", "parseOk", "truncated");
    /** 其中属于解析失败的子集 */
    private static final Set<String> PARSE_HARD = Set.of("parseOk", "truncated");
    private static final Set<String> STRUCTURE_HARD = Set.of("schema", "validated", "errors");
    private static final Set<String> DATA_HARD = Set.of("hasDataSource", "forbidInventedApis");
    private static final Set<String> APPLY_HARD = Set.of("applySmoke");

    private static final Map<String, Check> CHECKS = new LinkedHashMap<>();

    static {
        check("sse", "生成失败（模型没有返回结果）",
                "AI 生成流没有正常结束，没有产出页面，因此无法评估页面质量。",
                "先重跑；反复出现说明生成服务异常（模型/网关/超时），不是提示词或页面结构问题。",
                "generation");
        check("parseOk", "输出无法解析",
                "模型返回的内容无法解析为合法的 JSON，拿不到 PageSchema，因此无法评估页面质量。",
                "先重跑；反复出现时检查输出是否被截断或混入了非 JSON 内容。",
                "parse");
        check("truncated", "输出被截断",
                "模型输出超过长度上限，PageSchema 不完整，不能当作可用页面。",
                "精简需求或提高 maxTokens 后重跑；反复出现说明该题对当前模型过长。",
                "parse");
        check("schema", "页面结构不合法",
                "模型输出里没有可用的 PageSchema（缺失或不是对象）。",
                "先重跑；持续出现说明生成/解析链路没有返回 schema。",
                "structure");
        check("validated", "结构校验未通过",
                "生成了页面结构，但未通过服务端结构校验。",
                "查看校验错误并修复提示词/模板；这是页面本身的结构问题。",
                "structure");
        check("errors", "存在校验错误",
                "结构校验返回的错误数超过了用例允许的最大值。",
                "按校验错误修正页面结构或相关记忆/规则。",
                "structure");
        check("hasDataSource", "缺少数据来源",
                "数据组件（图表/表格/指标卡等）没有绑定真实数据来源，打开后是空壳。",
                "为数据组件补数据源/接口绑定。",
                "data");
        check("forbidInventedApis", "使用了不存在的接口",
                "页面引用了不在平台接口清单里的 URL 或接口，运行时会失败。",
                "改用 platformResources / 真实数据源，或修正接口路径。",
                "data");
        check("applySmoke", "应用后检查失败",
                "生成结果在应用/渲染烟测中出现错误（full 模式）。",
                "查看渲染报错详情；确认页面可渲染且无运行时异常。",
                "apply");
        // 以下两项通常只是观察项；若判据把它们加入 usableChecks，它们也会成为硬失败。
        check("warnings", "校验告警超标",
                "结构校验的告警数超过了用例允许的最大值。",
                "按告警提示修正页面结构；多数告警不影响页面打开。",
                "structure");
        check("dataBinding", "数据组件未绑定数据",
                "页面包含数据组件，但没有绑定数据接口或数据字段。",
                "为数据组件补 config.api.apiId 与字段映射。",
                "data");
    }

    private EvalCheckCatalog() {
    }

    private static void check(String code, String label, String description,
                              String advice, String category) {
        CHECKS.put(code, new Check(code, label, description, advice, category));
    }

    public record Check(String code, String label, String description,
                        String advice, String category) {
    }

    /** 单码说明；未知码保留原码并标注「未识别」，绝不伪造含义。 */
    public static Check get(String code) {
        String normalized = code == null ? "" : code.trim();
        Check known = CHECKS.get(normalized);
        if (known != null) {
            return known;
        }
        return new Check(normalized, normalized.isEmpty() ? "（空检查项）" : normalized,
                "未识别的检查项（后端尚未登记含义）", null, "unknown");
    }

    public static Map<String, Object> describe(String code) {
        Check info = get(code);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("code", info.code());
        row.put("label", info.label());
        row.put("description", info.description());
        if (info.advice() != null) {
            row.put("advice", info.advice());
        }
        row.put("category", info.category());
        return row;
    }

    /** 按输入顺序给出逐项说明（与 failedHardChecks 一一对应）。 */
    public static List<Map<String, Object>> describeAll(Collection<String> codes) {
        List<Map<String, Object>> rows = new ArrayList<>();
        if (codes == null) {
            return rows;
        }
        for (String code : codes) {
            rows.add(describe(code));
        }
        return rows;
    }

    /** 全量字典：{code: {label, description, advice?, category}}（不含 code 自身）。 */
    public static Map<String, Object> dictionary() {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Check info : CHECKS.values()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("label", info.label());
            row.put("description", info.description());
            if (info.advice() != null) {
                row.put("advice", info.advice());
            }
            row.put("category", info.category());
            result.put(info.code(), row);
        }
        return result;
    }

    public static boolean isGenerationFailure(Collection<String> hardChecks) {
        return containsAny(hardChecks, GENERATION_HARD);
    }

    public static boolean isParseFailure(Collection<String> hardChecks) {
        return containsAny(hardChecks, PARSE_HARD);
    }

    public static boolean isStructureFailure(Collection<String> hardChecks) {
        return containsAny(hardChecks, STRUCTURE_HARD);
    }

    public static boolean isDataFailure(Collection<String> hardChecks) {
        return containsAny(hardChecks, DATA_HARD);
    }

    public static boolean isApplyFailure(Collection<String> hardChecks) {
        return containsAny(hardChecks, APPLY_HARD);
    }

    private static boolean containsAny(Collection<String> values, Set<String> targets) {
        if (values == null || values.isEmpty()) {
            return false;
        }
        for (String value : values) {
            if (targets.contains(value)) {
                return true;
            }
        }
        return false;
    }
}
