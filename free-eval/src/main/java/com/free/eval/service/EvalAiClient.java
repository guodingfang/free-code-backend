package com.free.eval.service;

import java.util.Map;

/**
 * 调 free-ai 生成一个页面（内建于评测服务，不再需要外部 Node runner）。
 * <p>
 * 为什么直接调 free-ai 而不经网关：网关存在的意义是「对外统一鉴权」，
 * 而这是**内部服务到服务**的调用，走 {@code lb://} 直连即可。这样还有两个附带好处：
 * <ul>
 *   <li>不用维护服务账号 JWT —— 历史上 runner 就因为 15 分钟过期踩过
 *       「跑 20 分钟中途全 401、进度卡死、租约失效」的坑；</li>
 *   <li>少一跳，SSE 的延迟与超时都更容易判断。</li>
 * </ul>
 * 身份用 {@code X-User-Id / X-Username} 头传递 —— 这与网关注入给下游的方式一致，
 * 也是各服务信任上游的唯一依据（业务服务本身不做 JWT 校验）。
 */
public interface EvalAiClient {

    /**
     * 生成一次，返回终态。
     *
     * @param request 生成请求（scene / message / context）
     * @param evalRunId 评测运行 id，作为 {@code X-Eval-Run-Id} 传出：
     *                  让 free-ai 的埋点标成 {@code source=eval}，不污染线上指标
     * @param lessonMode {@code auto} / {@code off}，作为 {@code X-Lessons} 传出。
     *                  两臂对照就是靠它：同一个题库、同一份 prompt，只有"注不注入规则"不同
     * @return {done: {...}|null, error: {code,message}|null, totalMs}
     */
    Map<String, Object> generate(Map<String, Object> request, String evalRunId, String lessonMode);

    /** 不指定注入模式时按 {@code auto}：与线上行为一致 */
    default Map<String, Object> generate(Map<String, Object> request, String evalRunId) {
        return generate(request, evalRunId, null);
    }
}
