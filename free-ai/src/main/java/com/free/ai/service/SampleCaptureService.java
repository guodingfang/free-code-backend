package com.free.ai.service;

import java.util.List;
import java.util.Map;

/**
 * 协作样本采集：把「AI 初稿 → 人最终保存版」成对存下来。
 * <p>
 * <b>为什么这是整个闭环的第一步</b>：没有这对样本，就算不出 diff；
 * 算不出 diff，就永远只能派生"有什么"、派生不出"不该有什么"。
 * 而"不该有什么"恰恰是人纠正模型时最主要的信息。
 *
 * <h3>三条纪律</h3>
 * <ol>
 *   <li><b>绝不影响主链路</b>：采集是旁路。页面保存、采纳上报都必须在采集失败时照常成功。</li>
 *   <li><b>只存事实，不存原文</b>：{@code aiFacts} / {@code finalFacts} / {@code diff} 各几百字节；
 *       要看原文按 id 回查。</li>
 *   <li><b>只比结构</b>：不比布局与样式 —— 人拖动元素不产生任何断言。</li>
 * </ol>
 */
public interface SampleCaptureService {

    /**
     * 采集一次协作：AI 初稿 vs 人最终保存版。
     *
     * @param messageId AI 助手消息 id（初稿来源）；可为空（只有手搭页面）
     * @param pageId    人保存到的页面 id
     * @param adoption  asIs / edited / discarded
     * @param traceId   生成时的 runId，可空
     * @return {@code {captured, reason, sampleId, magnitude}}；失败时 {@code captured=false}
     */
    Map<String, Object> capture(String messageId, String pageId, String adoption, String traceId);

    /**
     * 手搭页面登记：人明确"这个页面是为这个需求做的"。
     * <p>
     * 没有 AI 初稿 → 无 diff → 只能派生正向断言。这是逻辑上无法绕过的：
     * 没有初稿就没有"人改了什么"。
     *
     * @param prompt 需求原文（人补的）
     */
    Map<String, Object> registerManual(String pageId, String prompt, Long moduleId);

    /**
     * 页面发布：把该页面的所有样本标成 {@code published=true}。
     * <p>
     * 比 adoption 更强的信号 —— adoption 只说明"我保存了"，发布说明"我认可它上线"。
     */
    Map<String, Object> markPublished(String pageId);

    /** 样本统计（给页面看采集是否真的在跑） */
    Map<String, Object> stats();

    /**
     * 样本列表（按创建时间倒序）。
     * <p>
     * <b>为什么需要它</b>：样本是整条链路的原料，但原来只有 {@link #stats()} 的计数，
     * 没有任何接口能把它们列出来。于是「登记为考题」之后人看不到任何痕迹，
     * 只能看到计数 +1 —— 而计数涨了却找不到东西，比不涨更让人困惑。
     *
     * @param source 可空：user / eval / manual
     * @param status 可空：observed / candidate / accepted / rejected
     * @param limit  最多返回几条（默认 50，上限 200）
     */
    List<Map<String, Object>> list(String source, String status, int limit);
}
