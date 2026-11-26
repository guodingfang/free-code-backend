package com.free.ai.service.support;

/**
 * 一次 SSE 流的不可变快照，供 payload 构建使用，避免把 StreamState 暴露给辅助类。
 * <p>
 * 字段命名约定：{@code messageId} 指**助手消息**的 id。与 {@code meta} 事件里
 * {@code userMessageId} 成对出现时，靠后者显式带 "user" 前缀区分。
 * 历史上这里叫 {@code assistantMessageId}，与 {@code done}/{@code error} 的
 * {@code messageId} 不一致，2026-11-26 统一为 {@code messageId}。
 */
public record AiStreamSnapshot(
        String conversationId,
        String userMessageId,
        String messageId,
        String sceneCode,
        String requestedModel,
        String promptVersion,
        long startedAt,
        String finishReason,
        String upstreamModel,
        int repairRounds,
        int parseRepairRounds,
        int reasoningChars) {
}
