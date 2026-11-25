package com.free.common.security;

/**
 * 评测上下文：标识「这次请求是评测脚本发起的」。
 * <p>
 * <b>为什么需要它</b>：评测脚本走的是和生产完全相同的 {@code /api/ai/chat/stream}，
 * 唯一的区别只有一个请求头。不区分来源的话，每跑一次全量评测就往线上指标里塞 11 条样本，
 * 把结构合法率、采用率拉向评测环境的水平——跑三轮全量，线上指标就被自己的评测淹了。
 * <p>
 * <b>为什么用请求头而不是塞进 context</b>：{@code BasePageScene} 会把整个 context
 * （含 {@code @JsonAnySetter} 收下的 extra）序列化进 prompt。把标记塞进 context 会直接
 * 改变生成行为，于是「评测」测的就不是线上那条链路了。
 * <p>
 * 与 {@link UserContext} 同构（ThreadLocal + 拦截器清理），生命周期完全一致。
 */
public class EvalContext {

    /** 评测脚本注入的请求头；有值即视为评测流量 */
    public static final String HEADER_EVAL_RUN_ID = "X-Eval-Run-Id";

    private static final ThreadLocal<String> runId = new ThreadLocal<>();

    private EvalContext() {
    }

    public static void set(String evalRunId) {
        if (evalRunId == null || evalRunId.isBlank()) {
            runId.remove();
            return;
        }
        runId.set(evalRunId.trim());
    }

    /** 评测 runId；非评测流量返回 {@code null} */
    public static String getRunId() {
        return runId.get();
    }

    /** 是否评测流量 */
    public static boolean isEval() {
        return runId.get() != null;
    }

    public static void clear() {
        runId.remove();
    }
}
