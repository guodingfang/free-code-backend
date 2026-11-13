package com.free.ai.service.support;

import com.free.ai.support.AiJson;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class AiStreamPayloadBuilderTest {

    private final AiStreamPayloadBuilder builder = new AiStreamPayloadBuilder(new AiJson());

    @Test
    void metaPayloadContainsStableIdentityAndTrustFlag() {
        AiStreamSnapshot snapshot = new AiStreamSnapshot(
                "c1", "u1", "a1", "page_generate", "model-x", "v1",
                1_700_000_000_000L, null, null, 0, 0, 0);

        Map<String, Object> meta = builder.meta(snapshot);

        assertThat(meta).containsEntry("conversationId", "c1")
                .containsEntry("userMessageId", "u1")
                .containsEntry("assistantMessageId", "a1")
                .containsEntry("scene", "page_generate")
                .containsEntry("resultTrusted", false);
        assertThat(meta.get("startedAt")).isNotNull();
    }
}
