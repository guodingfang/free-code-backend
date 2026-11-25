package com.free.ai.service;

import com.free.ai.model.document.AiGenMetric;

import java.util.Map;

/**
 * AI 自成长看板的数据来源。
 * <p>
 * 与 {@code /api/ai/eval/drift/*} 的区别：
 * <ul>
 *   <li>drift 是「每次跑评测」的宏观基线，一年几十条；</li>
 *   <li>growth 是「每次生成」的微观观测，一天几十条。</li>
 * </ul>
 * 前者回答「这一版比上一版好还是坏」，后者回答「整体在变好还是变坏」。
 */
public interface EvalGrowthService {

    /** 记录一次生成的观测点；任何异常都吞掉，不影响生成。 */
    void record(AiGenMetric metric);

    /**
     * 窗口内的汇总指标。
     *
     * @param days  窗口天数（1–180），越界会被夹取
     * @param scene 只看某个场景前缀（如 {@code page_}）；为空表示全部场景。
     *              必须支持过滤：10 个结构化场景不做业务校验，其 errorCount 恒 0，
     *              混进来会把零错率抬向 100%，和页面生成的真实质量无关。
     * @param includeEval 是否把评测脚本的样本算进来；默认 false。
     *              评测走的是和真实用户完全相同的接口，不排除就会污染线上指标。
     */
    Map<String, Object> summary(int days, String scene, boolean includeEval);

    /** 按天的趋势点；指纹变化处前端要断线。参数语义同 {@link #summary}。 */
    Map<String, Object> trend(int days, String scene, boolean includeEval);

    /** 默认口径（全部场景、排除评测）的汇总，保留给内部调用方。 */
    default Map<String, Object> summary(int days) {
        return summary(days, null, false);
    }

    default Map<String, Object> trend(int days) {
        return trend(days, null, false);
    }
}
