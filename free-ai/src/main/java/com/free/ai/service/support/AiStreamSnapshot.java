package com.free.ai.service.support;

/**
 * 一次 SSE 流的不可变快照，供 payload 构建使用，避免把 StreamState 暴露给辅助类。
 */
public record AiStreamSnapshot(
        String conversationId,
        String userMessageId,
        String assistantMessageId,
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
