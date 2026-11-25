package com.free.eval.service;

import java.util.Map;

/**
 * 变体状态操作与 A/B 裁决。
 * <p>
 * 为什么这几步要走 HTTP 而不是直接读库：`ai_gen_variants` 属于**生成域** ——
 * 变体的 adopted 状态会被注入每一次生产生成。它的写入必须经过 free-ai 自己的
 * 状态机（含审批/回退逻辑），free-eval 直接改表会绕过那些约束。
 * 所以这里是"发命令"，不是"读数据" —— 与 growth/variant 留在 free-ai 的边界一致。
 */
public interface EvalVariantClient {

    /**
     * 把变体置为某个状态。{@code test}=不注入、{@code adopt}=注入、{@code reject}=淘汰。
     */
    Map<String, Object> decide(String variantId, String action, String evalRunId);

    /**
     * 上报两臂指标并按阈值自动裁决。
     *
     * @param body {id, baseline:{errorCount,warningCount,caseCount,invalid,failed},
     *             candidate:{...}, autoDecide:true}
     */
    Map<String, Object> abResult(Map<String, Object> body, String evalRunId);
}
