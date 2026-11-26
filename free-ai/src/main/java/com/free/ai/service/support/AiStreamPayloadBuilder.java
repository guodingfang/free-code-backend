package com.free.ai.service.support;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.free.ai.service.support.ParsedResult;
import com.free.ai.service.support.StructuredWarnings;
import com.free.ai.support.AiJson;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * SSE meta / done 事件载荷。
 */
@Component
@RequiredArgsConstructor
public class AiStreamPayloadBuilder {

    private final AiJson aiJson;

    public Map<String, Object> meta(AiStreamSnapshot snapshot) {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("conversationId", snapshot.conversationId());
        meta.put("userMessageId", snapshot.userMessageId());
        // 与 userMessageId 成对：这里的 messageId 指助手消息。
        // 历史名 assistantMessageId 已统一掉（2026-11-26），三个事件现在都用 messageId。
        meta.put("messageId", snapshot.messageId());
        meta.put("scene", snapshot.sceneCode());
        meta.put("model", snapshot.requestedModel());
        meta.put("promptVersion", snapshot.promptVersion());
        meta.put("startedAt", Instant.ofEpochMilli(snapshot.startedAt()).toString());
        meta.put("resultTrusted", false);
        return meta;
    }

    public Map<String, Object> done(AiStreamSnapshot snapshot, String content, ParsedResult parsed,
                                    AiUsageCalculator.Usage usage, boolean truncated,
                                    String truncatedMessage, long durationMs) {
        Map<String, Object> done = new LinkedHashMap<>();
        done.put("conversationId", snapshot.conversationId());
        done.put("messageId", snapshot.messageId());
        done.put("finishReason", snapshot.finishReason() != null ? snapshot.finishReason() : "stop");
        done.put("content", content);
        ObjectNode result = parsed.toJson(aiJson);
        result.put("repairRounds", snapshot.repairRounds());
        result.put("parseRepairRounds", snapshot.parseRepairRounds());
        result.set("structuredWarnings",
                StructuredWarnings.build(aiJson.mapper().getNodeFactory(), parsed.getWarnings()));
        done.put("result", result);
        done.put("usage", AiUsageCalculator.payload(usage));
        done.put("durationMs", durationMs);
        done.put("truncated", truncated);
        done.put("truncatedMessage", truncatedMessage);
        done.put("reasoningChars", snapshot.reasoningChars());
        done.put("model", snapshot.requestedModel());
        done.put("upstreamModel", snapshot.upstreamModel());
        return done;
    }
}
