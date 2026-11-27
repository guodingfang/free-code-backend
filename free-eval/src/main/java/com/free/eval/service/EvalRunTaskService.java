package com.free.eval.service;

import java.util.List;
import java.util.Map;

/**
 * 评测运行任务：页面「跑评测」按钮 ↔ runner 拉取执行。
 * <p>
 * 三条硬约束（都在实现里）：
 * <ol>
 *   <li><b>互斥</b>：同一时刻只允许一个 queued/running 任务。一次全量烧 20 万 token，
 *       允许并发点两次等于允许烧两次钱；</li>
 *   <li><b>幂等</b>：同参数 10 分钟内重复提交返回已有任务，而不是新建；</li>
 *   <li><b>成本预告</b>：start 之前能拿到"约 N 次生成 / 预计 T 分钟"，页面据此二次确认。</li>
 * </ol>
 */
public interface EvalRunTaskService {

    /**
     * 页面发起一次运行。
     *
     * @param body {mode: struct|full|ab, caseIds?: [], repeat?: 1, variantId?, note?}
     *             {@code mode=ab} 时 {@code variantId} 必填，且用例数需 ≥5
     *             （少于 5 条两臂差异是模型随机性，不能据此裁决变体）
     * @return {taskId, status, total, mode, variantId, reused, estimate:{generations, minutes, tokens, arms?}}
     */
    Map<String, Object> start(Map<String, Object> body, String username);

    /** 任务详情（页面轮询进度用） */
    Map<String, Object> status(String taskId);

    /** 最近任务列表（页面显示"上一次什么时候跑的"） */
    List<Map<String, Object>> recent(int limit);

    /** 取消：queued 立即终态；running 标记取消，由 runner 下次心跳时放弃 */
    Map<String, Object> cancel(String taskId, String username);

    /**
     * 成本预告，不建任务。
     *
     * @param caseIds 空表示全集
     * @param repeat  轮次
     * @param mode    struct / full / ab；空或未知按 struct。
     *                ⚠️ {@code mode=ab} 必须能在这里算对：A/B 两臂各跑一遍，
     *                生成数是单臂的两倍，响应额外给 {@code arms=2}。
     *                原先这里写死 struct，导致 {@code arms} 分支不可达 ——
     *                而预估的意义正是"点确认之前先看到要花多少"，
     *                不能反过来靠 {@code start} 的响应才知道。
     */
    Map<String, Object> estimate(List<String> caseIds, int repeat, String mode);

    /**
     * runner 认领一条任务（拉模式）。
     * <p>
     * 认领会写租约（{@code leaseUntil}）；租约到期的 running 任务可被其它 runner 抢占，
     * 避免 runner 崩溃后任务永久卡在 running。
     */
    Map<String, Object> claim(String runnerId, String mode);

    /**
     * runner 上报进度 / 终态。
     *
     * @param body {stage?, done?, total?, status?, runId?, error?}
     */
    Map<String, Object> report(String taskId, String runnerId, Map<String, Object> body);
}
