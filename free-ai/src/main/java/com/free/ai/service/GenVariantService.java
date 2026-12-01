package com.free.ai.service;

import com.free.ai.model.document.AiGenVariant;

import java.util.List;
import java.util.Map;

/**
 * 变体管理（人工创作通道）。
 * <p>
 * 闭环：人提出候选 → 人看 → 人裁决 → 采纳的变体注入 prompt → 后续生成真的变了。
 * <p>
 * <b>A/B 自动裁决已移除</b>（2026-11-30）。原设计是跑两臂按错误数自动采纳，
 * 实测判不出来：11 条题时 1 条 = 9pt，而模型同题三轮会 4/11、9/11、7/11 波动，
 * 两臂差值落在噪声里。现在判断有效性靠「注入组 vs 基线组」的大样本相关性，
 * 决策由人做。
 */
public interface GenVariantService {

    /** 提出候选（模板化内容，人工或脚本触发） */
    AiGenVariant propose(String scope, String content, String reason);

    List<AiGenVariant> list(String status);

    AiGenVariant detail(String id);

    /**
     * 人工裁决。
     * <p>
     * {@code action} 只支持 {@code adopt} / {@code reject} / {@code retire}。
     * 采纳前会校验正文可读 —— 采纳是真正会拼进每一次生成的动作。
     */
    AiGenVariant decide(String id, String action, String by);

    /**
     * 当前已采纳、应注入 prompt 的变体（按版本升序，受 {@code maxAdopted} 与字符上限约束）。
     * <p>
     * 返回实体而不是纯文本：注入时要记下**注入了哪几条**（写进埋点），
     * 否则"变体有没有用"只能靠人回忆，连相关性都算不出来。
     */
    List<AiGenVariant> adoptedVariants();

    /** 已采纳变体的正文（{@link #adoptedVariants()} 的文本投影，保持既有调用方不变） */
    List<String> adoptedContents();

    /** 统计：各状态数量，供看板显示自治进度 */
    Map<String, Object> stats();
}
