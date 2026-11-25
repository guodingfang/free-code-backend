package com.free.ai.service;

import com.free.ai.model.document.AiQualitySuggestion;

import java.util.List;
import java.util.Map;

/**
 * 改进建议队列：把归因结果变成"该干什么"，并在 7 天后回答"有没有用"。
 * <p>
 * 没有这一层，看板只能告诉你"失败 30%"；有了它，"失败 30%"才会变成
 * "3 条契约偏差，改完预计需求覆盖 +8pt，7 天后回看"。
 */
public interface QualitySuggestionService {

    /**
     * 从最近的归因结果生成建议。
     * <p>
     * 幂等：按 {@code dedupKey}（类型 + 目标）去重，已有待处理建议时只更新证据、不新建。
     *
     * @param days 归因窗口
     * @return {created, refreshed, skipped, total}
     */
    Map<String, Object> generate(int days);

    /** 列表；status 为空返回全部（最多 50 条，避免一次拉爆页面） */
    List<Map<String, Object>> list(String status);

    /** 统计：各状态条数 + 效果裁决分布 */
    Map<String, Object> stats();

    /**
     * 裁决一条建议。
     *
     * @param id    建议 id
     * @param body  {action: accept|ignore, note?}
     */
    Map<String, Object> decide(String id, Map<String, Object> body, String username);

    /**
     * 效果回写：对已采纳且到期的建议，取目标维度的当前值并裁决。
     * <p>
     * 由定时任务调用；也可手动触发（运维想立刻看结果时）。
     *
     * @return {checked, effective, noEffect, worse}
     */
    Map<String, Object> writebackEffects();

    /** 按 id 取（内部用） */
    AiQualitySuggestion detail(String id);
}
