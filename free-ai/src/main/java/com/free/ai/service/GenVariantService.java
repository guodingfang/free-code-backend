package com.free.ai.service;

import com.free.ai.model.document.AiGenVariant;

import java.util.List;
import java.util.Map;

/**
 * 变体管理与自动裁决（P5 自治闭环）。
 * <p>
 * 闭环：人工/脚本提出候选 → A/B 真实生成对比 → 达标自动采纳、不达标自动淘汰 →
 * 采纳的变体由 {@link GenVariantInjector} 注入 prompt → 后续生成真的变了。
 */
public interface GenVariantService {

    /** 提出候选（模板化内容，人工或脚本触发） */
    AiGenVariant propose(String scope, String content, String reason);

    List<AiGenVariant> list(String status);

    AiGenVariant detail(String id);

    /** 人工裁决（覆盖自动结果；A/B 进行中会被拒，见 {@link #isAbRunning}） */
    AiGenVariant decide(String id, String action, String by);

    /**
     * 该变体是否正在 A/B（有 queued / running 的 ab 任务指向它）。
     * <p>
     * 前端据此把「采纳 / 淘汰」按钮置灰并显示「正在 A/B 中」：
     * 候选臂期间变体状态本来就是 `adopted`（注入所需），不标出来人会误以为已经采纳，
     * 而 A/B 跑完的自动裁决会覆盖人的决定。后端 {@code decide} 也已拒绝，
     * 这里是让界面提前说清楚，而不是点了才报错。
     */
    boolean isAbRunning(String variantId);

    /** 当前已采纳、应注入 prompt 的变体内容（按版本升序，受上限约束） */
    List<String> adoptedContents();

    /**
     * 记录一次 A/B 结果并按阈值自动裁决。
     *
     * @param id          变体 id
     * @param baseline    基线指标 {errorCount, warningCount, caseCount}
     * @param candidate   候选指标（同上）
     * @param autoDecide  是否自动采纳/淘汰
     */
    Map<String, Object> recordAbResult(String id, Map<String, Integer> baseline,
                                       Map<String, Integer> candidate, boolean autoDecide);

    /** 统计：各状态数量，供看板显示自治进度 */
    Map<String, Object> stats();
}
