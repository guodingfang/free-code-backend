package com.free.eval.support;

import org.springframework.util.StringUtils;

/**
 * 评测题的展示名兜底。
 * <p>
 * 回归页、测试题结果弹窗、题库列表、健康度都要用同一套命名；题库里历史题可能没有 name，
 * 各处各自兜底会出现「同一道题在列表叫 A、在健康度叫 B」。
 * <p>
 * 规则：有 name 用 name；没有就用 prompt 前 20 字；两者都没有用「未命名测试题」。
 */
public final class EvalCaseNames {

    public static final String UNNAMED = "未命名测试题";
    public static final int PROMPT_NAME_CHARS = 20;

    private EvalCaseNames() {
    }

    public static String of(String name, String prompt) {
        if (StringUtils.hasText(name)) {
            return name.trim();
        }
        if (StringUtils.hasText(prompt)) {
            String flat = prompt.replaceAll("\\s+", " ").trim();
            if (!flat.isEmpty()) {
                return flat.length() <= PROMPT_NAME_CHARS
                        ? flat : flat.substring(0, PROMPT_NAME_CHARS);
            }
        }
        return UNNAMED;
    }
}
