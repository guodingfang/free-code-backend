package com.free.eval.service;

import java.util.List;
import java.util.Map;

/**
 * 题库健康度：哪道题还有区分度，哪道题该退役。
 * <p>
 * 题库只增不减会逐渐失效 —— 一道题通过率长期 100%，说明模型早就会了，
 * 它占着评测时间却不产生信息；长期 0% 可能是题本身有问题。
 * 这两种都该被看见，否则"题库有 50 条"这个数字会给人虚假的安全感。
 */
public interface EvalCaseHealthService {

    /**
     * 逐题表现。
     *
     * @param days 观察窗口（天）；≤0 取默认 30
     * @return {summary:{total,healthy,tooEasy,tooHard,stale,hints}, cases:[{caseId,caseName,
     *         runs,passed,passRate,requirementRate,lastFailingAt,verdict}]}
     */
    Map<String, Object> health(int days);

    /** 把一次 run 的逐题结果落库（执行器收尾时调用） */
    void recordRun(String runId, String setVersion, List<Map<String, Object>> caseResults);
}
