package com.free.ai.service;

import java.util.List;
import java.util.Map;

/**
 * 「记忆」被用上了没有：最近哪些生成用到了哪些记忆。
 * <p>
 * <b>为什么需要它</b>：模块改成「Agent 记忆」之后，最容易让人认为它没用的一点是
 * 「我看不到它在哪起作用」。{@code ai_quality_items.injectionCount} 只给了一个累计数；
 * 「最近一次生成用了哪几条」这件事一直埋在最底层：
 * {@code ai_gen_metrics.lessonIds} 里记着每次生成实际注入的记忆 id，但没有任何接口读它。
 * <p>
 * 这里只读 {@code ai_gen_metrics}（埋点本来就在写），**不新增采集、不新增集合**。
 * 不返回 prompt / schema，只返回记忆标题与生成元信息。
 */
public interface MemoryUsageService {

    /**
     * 窗口内用到了记忆的生成记录（最近 N 条）+ 汇总。
     *
     * @param days  观察窗口（天）；≤0 取 30，上限 180
     * @param limit 最多返回几条 usages；≤0 取 20，上限 100
     * @return {days, limit, total, hitTotal, bySource, usages}；
     *         {@code total} 是窗口内「用过至少一条记忆」的生成次数，不受 limit 影响
     */
    Map<String, Object> usages(int days, int limit);

    /**
     * 把一组记忆 id 解析成可展示的条目（id / title / kind / status）。
     * <p>
     * 找不到的 id 不静默丢弃：返回 {@code {id, title:"（已删除）", missing:true}}，
     * 否则「命中 3 条，只看到 2 条」会让人以为统计错了。
     */
    List<Map<String, Object>> resolve(List<String> ids);
}
