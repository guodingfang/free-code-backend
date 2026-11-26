package com.free.ai.service;

import java.util.Map;

/**
 * 采用率采集：用户最后怎么用这次生成的。
 * <p>
 * 为什么这是整块质量体系里**最重要也最缺**的信号：
 * 结构合法、能渲染、断言通过，这些只证明"产物能编译"；
 * 只有人真的点了保存，才证明它**有用**。没有采用率，
 * 看板永远只能回答"合不合法"，回答不了"行不行"。
 */
public interface QualityAdoptionService {

    /**
     * 记录一次采用结果。
     * <p>
     * 幂等：同一消息重复上报以**最后一次**为准（用户可能先改后丢）。
     *
     * @param body {conversationId?, messageId?, action, editedRatio?}（旧名 assistantMessageId 仍接受）
     *             action ∈ asIs / edited / discarded
     * @return {updated, adoption, messageId}；找不到对应观测时 updated=false 而不是报错
     *         —— 前端埋点失败不该打扰用户，也不该让保存流程报错
     */
    Map<String, Object> report(Map<String, Object> body);
}
