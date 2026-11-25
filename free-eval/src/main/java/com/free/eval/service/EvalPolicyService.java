package com.free.eval.service;

import java.util.List;
import java.util.Map;

/**
 * 生成质量判据的存取。
 * <p>
 * 判据进库的核心目的是**可变更、可追溯**：改判据不用改代码，每次评测记下用的是哪一版。
 * 库为空时给一份 bootstrap 默认值（见 {@link #activePolicy()}），保证新环境冷启动能跑，
 * 但那份默认值只是起点 —— 一旦库里有数据就以库为准。
 */
public interface EvalPolicyService {

    /**
     * 当前生效判据（含 {@code source: mongo|bootstrap}，让调用方知道读的是库还是兜底）。
     *
     * @return 非 null：库为空时返回内置 bootstrap 值
     */
    Map<String, Object> activePolicy();

    /** 判据版本列表 */
    List<Map<String, Object>> versions();

    /**
     * 保存一份判据并按需生效。
     *
     * @param body     判据内容（同 {@code ai_eval_policy} 字段）
     * @param activate 是否立即生效
     */
    Map<String, Object> save(Map<String, Object> body, String username, boolean activate);

    /** 切换生效版本 */
    Map<String, Object> activate(String version, String username);
}
