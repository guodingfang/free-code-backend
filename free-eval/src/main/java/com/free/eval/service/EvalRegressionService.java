package com.free.eval.service;

import java.util.List;
import java.util.Map;

/**
 * 可用率回归：拿**最近几次评测**比可用率，看有没有退步。
 * <p>
 * 这是替代「基线漂移」的东西。区别很关键：
 * <ul>
 *   <li>旧漂移比的是**结构快照**（接口/字段/组件的增减），把「换了个等价接口」也算成破坏性变更，
 *       而接口细节本来就不该决定页面能不能用；</li>
 *   <li>回归比的是**可用率本身**：上次 11/11 可用、这次 9/11，退步 2 条 —— 这才是用户能感知的。</li>
 * </ul>
 * 而且不需要单独的基线集合：{@code ai_eval_runs} 里每次都记了 usable 与逐用例结果，
 * 少一套快照（每次几百 KB × 用例数）也就少一处会过期的数据。
 */
public interface EvalRegressionService {

    /**
     * 最近若干次评测的可用率序列 + 与上一次的差异。
     *
     * @param limit 取最近多少次（1~50）
     * @return {points:[{runId,generatedAt,usable,total,usableRate,metricVersion}],
     *         latest, previous, delta, regressed:[caseId], fixed:[caseId], crossMetricVersion:bool}
     */
    Map<String, Object> latest(int limit);

    /**
     * 两次 run 的对照（两臂）。
     * <p>
     * 这是唯一能回答"规则/变体到底有没有让生成变好"的入口：
     * 同一份题库、同一份 prompt，只有"注不注入"这一处不同。
     * 只比较**两次都测过**的用例 —— 只跑了一部分时，没测到的不算退步。
     *
     * @param baselineRunId 基线臂（{@code lessonMode=off}）
     * @param candidateRunId 候选臂（{@code lessonMode=auto}）
     */
    Map<String, Object> compare(String baselineRunId, String candidateRunId);

    /** 单次 run 的逐用例可用明细（看某次为什么掉） */
    List<Map<String, Object>> cases(String runId);
}
