package com.free.ai.client.chat;

import com.free.ai.support.AiJson;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ChatChunkParserTest {

    private final ChatChunkParser parser = new ChatChunkParser(new AiJson());

    @Test
    void parsesReasoningChunk() {
        ChatChunk chunk = parser.parse("""
                {"id":"1","model":"upstream-model-a","choices":[{"index":0,"delta":{"reasoning_content":"先分析"},"finish_reason":null}]}
                """);
        assertThat(chunk).isNotNull();
        assertThat(chunk.getReasoningContent()).isEqualTo("先分析");
        assertThat(chunk.getContent()).isNull();
        assertThat(chunk.getUpstreamModel()).isEqualTo("upstream-model-a");
    }

    @Test
    void parsesContentAndFinishReason() {
        ChatChunk chunk = parser.parse("""
                {"choices":[{"delta":{"content":"{\\"a\\":1}"},"finish_reason":"stop"}]}
                """);
        assertThat(chunk).isNotNull();
        assertThat(chunk.getContent()).isEqualTo("{\"a\":1}");
        assertThat(chunk.getFinishReason()).isEqualTo("stop");
    }

    @Test
    void parsesUsageOnlyChunk() {
        ChatChunk chunk = parser.parse("""
                {"model":"upstream-model-b","choices":[],"usage":{"prompt_tokens":10,"completion_tokens":20,"total_tokens":30}}
                """);
        assertThat(chunk).isNotNull();
        assertThat(chunk.getUsage()).isNotNull();
        assertThat(chunk.getUsage().getTotalTokens()).isEqualTo(30);
        assertThat(chunk.getUpstreamModel()).isEqualTo("upstream-model-b");
    }

    @Test
    void parsesDoneMarker() {
        ChatChunk chunk = parser.parse("[DONE]");
        assertThat(chunk).isNotNull();
        assertThat(chunk.isDone()).isTrue();
    }

    @Test
    void ignoresEmptyDeltaAndMalformedData() {
        assertThat(parser.parse("""
                {"choices":[{"delta":{"role":"assistant"}}]}
                """)).isNull();
        assertThat(parser.parse("not-json")).isNull();
        assertThat(parser.parse("")).isNull();
    }
}
