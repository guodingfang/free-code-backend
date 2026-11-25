package com.free.common.security;

/**
 * 调用方追踪 id：把「上游编排层的一次运行」与「本服务的若干次生成」对上。
 * <p>
 * <b>为什么需要它</b>：编辑器里的 AI 助手走的是 free-agent（独立服务、独立存储），
 * 一次 Agent 运行可能调用 free-ai 多次（plan → generate → repair）。
 * 前端只拿得到 **Agent 的** {@code runId}，拿不到 free-ai 的 {@code assistantMessageId}。
 * 没有这根线，「用户到底采不采用这次生成」就永远挂不回质量指标——
 * 而采用率恰恰是唯一能回答"质量行不行"的信号。
 * <p>
 * 做法：调用方把 {@code X-Trace-Id: <自己的 runId>} 随请求发过来，
 * 本服务把它写进观测记录；前端上报采用时回传同一个值即可精确命中。
 * <p>
 * 与 {@link EvalContext} 的区别：那个标识"这是评测流量"（要排除出统计），
 * 这个标识"这是哪一次上游运行"（要能被业务动作命中）。两者可以同时存在。
 */
public class TraceContext {

    /** 上游注入的追踪 id；缺失表示调用方没有提供 */
    public static final String HEADER_TRACE_ID = "X-Trace-Id";

    private static final ThreadLocal<String> traceId = new ThreadLocal<>();

    private TraceContext() {
    }

    public static void set(String value) {
        if (value == null || value.isBlank()) {
            traceId.remove();
            return;
        }
        traceId.set(value.trim());
    }

    public static String getTraceId() {
        return traceId.get();
    }

    public static void clear() {
        traceId.remove();
    }
}
