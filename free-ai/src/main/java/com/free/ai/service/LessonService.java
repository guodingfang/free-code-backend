package com.free.ai.service;

import com.free.ai.model.document.AiGenLesson;

import java.util.List;
import java.util.Map;

/**
 * 规则台账：列表、裁决、预览、统计。
 * <p>
 * 「预览」是这个模块最重要的一个端点：它让人在**上线前**看到"这次到底会注入哪几句"。
 * 没有它，任何"自动学到的东西"都只能靠信任；而这个系统的信任成本极高 ——
 * 一条错规则会跟着每一次生成，看板却完全看不出来。
 */
public interface LessonService {

    List<Map<String, Object>> list(String status, String kind);

    Map<String, Object> stats();

    /** @param action activate / retire / graduate */
    AiGenLesson decide(String id, String action, String text, String username);

    /**
     * 预览：给定场景与需求，返回"这次会注入哪几条"。
     *
     * @param pageSchema 可选；传了就按组件闸门过滤
     */
    Map<String, Object> preview(String layer, String scene, String message, Object pageSchema);

    /** 立即跑一轮挖取 */
    Map<String, Object> refresh(int days);

    /**
     * 批量裁决。
     * <p>
     * 为什么需要：一条一条点在人机协作里不成立 —— 一次挖取常常产出 5-10 条草稿，
     * 逐条调用意味着 10 个来回。而批量必然出现部分失败（某条状态已变、某条正文不可读），
     * 所以这里**不整体回滚**：返回逐条结果，让人看到哪几条没成、为什么。
     *
     * @return {total, succeeded, failed, results:[{id, ok, status, message}]}
     */
    Map<String, Object> decideBatch(List<String> ids, String action, String username);

    /**
     * 某一层当前生效的规则（只给 id 与正文）。
     * <p>
     * 供 Agent 拉取 reason 层规则用：ReAct 的决策是一次独立的 LLM 调用，
     * 它看不到 free-ai 的 prompt，所以那层规则必须由 Agent 自己取回并拼进决策消息。
     * <p>
     * 只返回正文、不返回证据：Agent 拿证据没用，而证据里带用例 id 与失败细节。
     */
    List<Map<String, Object>> activeForLayer(String layer);
}
