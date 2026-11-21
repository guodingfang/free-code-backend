package com.free.ai.service;

import com.free.ai.client.chat.ChatMessage;
import com.free.ai.service.support.ParsedResult;

import java.time.Duration;
import java.util.List;

/**
 * 解析失败后的 JSON 修复 / 重新生成。
 */
public interface PageParseRepairService {

    RepairOutcome repair(String rawContent, List<String> parseWarnings);

    RepairOutcome repair(String rawContent, List<String> parseWarnings,
                         List<ChatMessage> originalMessages);

    /**
     * 带显式超时预算的修复。
     * <p>
     * 本阶段内部可能发起两次模型调用（修 JSON + 重新生成），
     * 因此实现方按「截止时间」分配剩余预算，而不是给每次调用同一份超时，
     * 否则最坏情况跑掉两倍预算，会顶穿整条 SSE 的总超时。
     *
     * @param timeout 本阶段整体预算；null 表示不额外约束
     */
    RepairOutcome repair(String rawContent, List<String> parseWarnings,
                         List<ChatMessage> originalMessages, Duration timeout);

    record RepairOutcome(ParsedResult parsed, int promptTokens, int completionTokens) {
    }
}
