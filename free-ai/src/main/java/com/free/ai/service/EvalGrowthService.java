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

    /** 窗口内的汇总指标。 */
    Map<String, Object> summary(int days);

    /** 按天的趋势点；指纹变化处前端要断线。 */
    Map<String, Object> trend(int days);
}
