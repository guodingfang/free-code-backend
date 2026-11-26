package com.free.eval.support;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 评测任务的**阶段码**（机器可读），与 {@code status} 分工不同：
 * <ul>
 *   <li>{@code status}：任务的整体状态 —— queued / running / succeeded / failed / cancelled；</li>
 *   <li>{@code stage}：运行中处在**哪个环节** —— 本类。</li>
 * </ul>
 * <p>
 * ⚠️ 为什么要有这个类：{@code stage} 原先是个自由文本字段，执行器往里写中文
 * （{@code "生成中"} / {@code "已完成 P2-G09"} / {@code "臂A（基线，不注入）"}），
 * 旧 runner 写英文（{@code "done"} / {@code "generate"}）—— 一个字段同时承担
 * 「状态码」和「展示文案」两种语义，而且文案里还带动态内容（用例 id）。
 * <p>
 * 后果很实际：前端拿枚举去映射，除了三个英文值之外**全都映射不出来**；
 * 想按阶段判断"现在是在生成还是在渲染"根本做不到，只能把原始字符串直接显示。
 * <p>
 * 现在的契约：
 * <pre>
 * stage      稳定枚举，前端用它决定图标/文案/逻辑
 * stageText  给人看的中文，可含动态内容（用例 id、裁决结果），直接展示即可
 * </pre>
 * 两者都由后端给出，前端不需要自己拼中文，也不需要猜。
 */
public final class EvalStage {

    /** 刚建好，还没被任何执行器领取 */
    public static final String QUEUED = "queued";
    /** 逐条生成中（{@code stageText} 会带"已完成 P2-G09"这类进度） */
    public static final String GENERATE = "generate";
    /** 渲染烟测中（仅 full 模式，逐个 schema 真跑一遍编辑器） */
    public static final String RENDER = "render";
    /** A/B 臂A：基线（变体置 testing，不注入） */
    public static final String AB_BASELINE = "ab_baseline";
    /** A/B 臂B：候选（变体置 adopted，注入） */
    public static final String AB_CANDIDATE = "ab_candidate";
    /** A/B 自动裁决中（已恢复 testing，正在按阈值算 delta） */
    public static final String AB_DECIDE = "ab_decide";
    /** 流程结束（成功或失败都到这里，具体看 status） */
    public static final String DONE = "done";
    /** 已取消 */
    public static final String CANCELLED = "cancelled";

    private static final Set<String> ALL = new LinkedHashSet<>(java.util.List.of(
            QUEUED, GENERATE, RENDER, AB_BASELINE, AB_CANDIDATE, AB_DECIDE, DONE, CANCELLED));

    private EvalStage() {
    }

    /** 全部合法阶段码，供接口暴露给前端（{@code /runs/stages}） */
    public static Set<String> all() {
        return java.util.Collections.unmodifiableSet(ALL);
    }

    public static boolean isKnown(String stage) {
        return stage != null && ALL.contains(stage);
    }

    /**
     * 历史数据的归一化：把旧值映射到新枚举。
     * <p>
     * 旧 runner 写过 {@code "generate"}（合法）、{@code "done"}（合法），
     * 但更早的漂移时代还有 {@code "drift"} / {@code "apply"} / {@code "publish"} ——
     * 那三步随漂移一起删除了，永远不会再产生。这里把它们折叠成 {@link #GENERATE} / {@link #DONE}，
     * 免得前端要么为死值写映射，要么显示成未知。
     */
    public static String normalize(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.trim();
        if (ALL.contains(value)) {
            return value;
        }
        // 漂移时代的死值：那时 apply/publish 属于同一次"跑完再发布"的连续动作，
        // 现在评测结果由执行器自动落库，没有这两步了。
        return switch (value) {
            case "apply", "publish" -> DONE;
            case "drift" -> GENERATE;
            default -> null;
        };
    }
}
