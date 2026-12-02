package com.free.ai.service;

import java.util.List;
import java.util.Map;

/**
 * 候选题：从协作样本派生出"可以考的一道题"，等人确认后进题库。
 * <p>
 * <b>三层控制权严格分离</b>：
 * <table border="1">
 *   <tr><th>层</th><th>谁做</th><th>能自动吗</th></tr>
 *   <tr><td>触发</td><td>定时任务 / 人点按钮</td><td>✅ 但只生成「候选」</td></tr>
 *   <tr><td>派生断言</td><td>确定性代码（SchemaFacts + SchemaDiff + 固定规则）</td><td>✅ 零 LLM</td></tr>
 *   <tr><td>进题库</td><td><b>只有人 accept</b></td><td>❌ 永不自动</td></tr>
 * </table>
 * <p>
 * 派生不让 LLM 参与，是因为断言必须可复现、可 review、可单测。
 * 同一份数据两次跑出不同断言的评测是不可信的。
 */
public interface CandidateService {

    /**
     * 从样本生成候选。
     *
     * @param days          观察窗口（天）
     * @param limit         最多生成几条（一次别刷几十条，人审不过来）
     * @param requireEdited 只取"人真的改过"的样本（magnitude &gt; 0）
     * @return {scanned, created, skippedDuplicate, skippedNoPrompt, skippedEval}
     */
    Map<String, Object> generate(int days, int limit, boolean requireEdited);

    /** 候选列表（按改动规模降序：越改得多越值得看） */
    List<Map<String, Object>> list(String status);

    /**
     * 接受一条候选 → 写进题库。
     *
     * @param overrides 人改过的部分：{name, category, expect, expectNotes, removeKeys}
     *                  —— 派生只是初稿，人可以改严/改松
     */
    Map<String, Object> accept(String id, Map<String, Object> overrides, String username);

    /** 拒绝一条候选（记原因，避免下次又派生同一条） */
    Map<String, Object> reject(String id, String reason, String username);

    /** 候选详情（含完整 expect 与每条的 why） */
    Map<String, Object> detail(String id);

    Map<String, Object> stats();
}
