package com.free.ai.service;

import com.free.ai.client.chat.ChatMessage;
import com.free.ai.service.support.ParsedResult;

import java.util.List;

/**
 * 解析失败后的 JSON 修复 / 重新生成。
 */
public interface PageParseRepairService {

    RepairOutcome repair(String rawContent, List<String> parseWarnings);

    RepairOutcome repair(String rawContent, List<String> parseWarnings,
                         List<ChatMessage> originalMessages);

    record RepairOutcome(ParsedResult parsed, int promptTokens, int completionTokens) {
    }
}
