package com.free.ai.client.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.support.AiJson;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 解析标准对话流式 chunk。单独成类便于单测。
 * <p>
 * 兼容 {@code delta.content}、{@code reasoning_content}、{@code usage} 与 {@code [DONE]}；
 * 不包含任何厂商特有字段。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChatChunkParser {

    private final AiJson aiJson;

    /**
     * 返回 null 表示该 chunk 没有可用信息（例如只有 role）。
     * 解析失败也返回 null，单条坏 chunk 不应中断整条流。
     */
    public ChatChunk parse(String data) {
        if (data == null || data.isBlank()) {
            return null;
        }
        if ("[DONE]".equals(data.trim())) {
            return ChatChunk.builder().done(true).build();
        }
        JsonNode node = aiJson.tryRead(data);
        if (node == null || !node.isObject()) {
            log.warn("忽略无法解析的上游 SSE chunk");
            return null;
        }

        String upstreamModel = text(node, "model");
        ChatChunk.Usage usage = parseUsage(node.path("usage"));

        JsonNode choices = node.path("choices");
        if (!choices.isArray() || choices.isEmpty()) {
            return usage == null ? null : ChatChunk.builder()
                    .usage(usage)
                    .upstreamModel(upstreamModel)
                    .build();
        }

        JsonNode choice = choices.get(0);
        if (choice == null || !choice.isObject()) {
            return usage == null ? null : ChatChunk.builder()
                    .usage(usage)
                    .upstreamModel(upstreamModel)
                    .build();
        }

        JsonNode delta = choice.path("delta").isObject() ? choice.path("delta") : choice.path("message");
        String content = text(delta, "content");
        String reasoning = text(delta, "reasoning_content");
        String finishReason = text(choice, "finish_reason");

        if (content == null && reasoning == null && finishReason == null && usage == null) {
            return null;
        }
        return ChatChunk.builder()
                .content(content)
                .reasoningContent(reasoning)
                .finishReason(finishReason)
                .usage(usage)
                .upstreamModel(upstreamModel)
                .build();
    }

    private ChatChunk.Usage parseUsage(JsonNode usage) {
        if (usage == null || !usage.isObject()) {
            return null;
        }
        Integer prompt = intValue(usage, "prompt_tokens");
        if (prompt == null) {
            prompt = intValue(usage, "input_tokens");
        }
        Integer completion = intValue(usage, "completion_tokens");
        if (completion == null) {
            completion = intValue(usage, "output_tokens");
        }
        Integer total = intValue(usage, "total_tokens");
        if (prompt == null && completion == null && total == null) {
            return null;
        }
        return ChatChunk.Usage.builder()
                .promptTokens(prompt)
                .completionTokens(completion)
                .totalTokens(total)
                .build();
    }

    private String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isTextual() ? value.asText() : null;
    }

    private Integer intValue(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isNumber() ? value.asInt() : null;
    }
}
