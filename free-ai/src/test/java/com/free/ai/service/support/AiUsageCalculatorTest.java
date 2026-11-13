package com.free.ai.service.support;

import com.free.ai.client.chat.ChatChunk;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class AiUsageCalculatorTest {

    @Test
    void addsRepairTokensToUpstreamUsage() {
        ChatChunk.Usage usage = new ChatChunk.Usage();
        usage.setPromptTokens(10);
        usage.setCompletionTokens(5);
        usage.setTotalTokens(15);

        AiUsageCalculator.Usage result = AiUsageCalculator.calculate(usage, 2, 1, "", "");

        assertThat(result.promptTokens()).isEqualTo(12);
        assertThat(result.completionTokens()).isEqualTo(6);
        assertThat(result.totalTokens()).isEqualTo(18);
        assertThat(result.estimated()).isFalse();
    }

    @Test
    void estimatesFromContentLengthWhenUsageMissing() {
        AiUsageCalculator.Usage result = AiUsageCalculator.calculate(null, 0, 0, "1234", "56");

        assertThat(result.totalTokens()).isEqualTo(3);
        assertThat(result.estimated()).isTrue();
    }

    @Test
    void buildsPayloadAndTokenLimitMessage() {
        AiUsageCalculator.Usage usage = new AiUsageCalculator.Usage(1, 2, 3, false);
        Map<String, Object> payload = AiUsageCalculator.payload(usage);

        assertThat(payload).containsEntry("totalTokens", 3).containsEntry("estimated", false);
        assertThat(AiUsageCalculator.tokenLimitMessage(100)).contains("max_tokens=100");
    }
}
