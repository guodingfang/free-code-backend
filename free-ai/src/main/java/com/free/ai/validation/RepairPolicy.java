package com.free.ai.validation;

import java.util.Set;

/**
 * 「这一轮结果值不值得再修一次」的判定。
 * <p>
 * 抽成独立类是为了可测试：规则本身很容易被后续改动带偏
 * （比如有人顺手把 NO_DATA_BINDING 加进来，就会让每次生成都白烧一轮修复）。
 * <p>
 * 历史背景：早期只按 {@code errors} 触发修复，而 778 份零错误结果里有 114 条 PROP_TYPE 告警，
 * 意味着修复几乎从不发生，那些类型错误一直留着。现在让「改一下就能好」的类型告警也触发修复。
 */
public final class RepairPolicy {

    /**
     * 值得为它再生成一轮的告警码。
     * <p>
     * 只收类型类问题：模型改一下属性类型就好。
     * 刻意**不含** {@code NO_DATA_BINDING}（要先在数据源管理里建资源，重新生成也改不了）
     * 和 {@code CONTRACT_STYLE_DEFAULTED}（默认值补齐，不算错）。
     */
    public static final Set<String> REPAIRABLE_WARNING_CODES = Set.of(
            "PROP_TYPE", "UNKNOWN_PROP",
            // 查询表单/首屏：模型改 defaultValues / events / autoLoad 就能修好（2026-12-23 山西训练）
            "SEARCH_FORM_EVENTS_MISSING", "SEARCH_FORM_FIELD_UNBOUND", "FIRST_SCREEN_NO_DATA");

    private RepairPolicy() {
    }

    /**
     * @param result 最近一次校验结果；null 视为不需要修
     * @return true 表示还有值得尝试的修复
     */
    public static boolean needsRepair(ValidationResult result) {
        if (result == null) {
            return false;
        }
        if (result.getErrors() != null && !result.getErrors().isEmpty()) {
            return true;
        }
        if (result.getWarnings() == null || result.getWarnings().isEmpty()) {
            return false;
        }
        for (ValidationIssue issue : result.getWarnings()) {
            if (issue == null || issue.getCode() == null) {
                continue;
            }
            if (REPAIRABLE_WARNING_CODES.contains(issue.getCode())) {
                return true;
            }
        }
        return false;
    }
}
