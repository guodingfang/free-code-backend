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
     * 从一条样本**立即**派生候选（不等定时扫描）。
     * <p>
     * <b>为什么需要它</b>：人点「登记为考题」是一个**明确意图** ——
     * 他就是在说"这个页面要当考题"。如果只落一条样本、等他去点「生成候选」，
     * 表现就是"登记完什么都没出现"，他会认为没生效。
     * <p>
     * 自动触发（{@link #generate}）与手动触发走**同一套派生规则**，
     * 差别只在"谁来发起"：自动扫描要过 requireEdited 等闸门，
     * 手动登记是人的直接指令，直接派生。
     *
     * @return 派生的候选；样本不存在或已配错对时返回 {@code null}
     */
    Map<String, Object> deriveFromSample(String sampleId);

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

    /**
     * 题目被删除后，解除候选与它的绑定。
     * <p>
     * <b>为什么必须有这一步</b>：删题只删 {@code ai_eval_cases}，候选仍是
     * {@code accepted} 且挂着已失效的 {@code caseId}。于是那个页面被**永久锁住** ——
     * 人想重新登记会被"已是一道题"挡住，而题库里其实已经没有那道题了。
     * <p>
     * 处理：把该 caseId 的候选退回 {@code candidate} 并清空 caseId，
     * 这样页面重新可登记（而且不需要它重新采集样本）。
     *
     * @return 受影响的候选数
     */
    int unlinkCase(String caseId);

    /**
     * 手动解除某条候选的「已进题库」状态（人自救用）。
     * <p>
     * <b>为什么需要一个手动接口</b>：解绑依赖 free-eval 删题后回调 free-ai。
     * 回调是旁路（token 未配、服务临时不可用都会失败），一旦失败那个页面就**永久锁死** ——
     * 人想重新登记会被「已是一道题」挡住，而题库里其实已经没有那道题。
     * 自动回调 + 手动兜底，缺一条用户在故障时就没有任何出路。
     * <p>
     * <b>会先问题库那道题还在不在</b>：
     * <ul>
     *   <li>题还在 → 拒绝。否则候选退回后可再收一次，同一页面就会有两道题；</li>
     *   <li>题已不在 → 退回 candidate，页面重新可登记；</li>
     *   <li>题库查不了 → 拒绝（不能把"查不到"当成"不存在"）。</li>
     * </ul>
     *
     * @return {id, reset, caseId, pageId, status}
     */
    Map<String, Object> reset(String id, String username);

    Map<String, Object> stats();
}
