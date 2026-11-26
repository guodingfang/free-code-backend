package com.free.ai.service.support;

import com.free.ai.service.support.AiUsageCalculator;
import com.free.ai.service.support.ParsedResult;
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
                .containsEntry("messageId", "a1")
                .containsEntry("scene", "page_generate")
                .containsEntry("resultTrusted", false);
        assertThat(meta.get("startedAt")).isNotNull();
    }

    /**
     * 三个事件（meta / done / error）必须用同一个字段名。
     * <p>
     * 历史问题：meta 叫 {@code assistantMessageId}、done 叫 {@code messageId}，
     * 前端从 done 取到值、却按 meta 的名字写，或者反过来，
     * 会拿到 {@code undefined} 并**静默**让采用率上报降级到会话兜底 ——
     * 匹配到另一次生成，数据看着有其实全错。
     * <p>
     * 所以这里不只断言新名字存在，还要断言旧名字**不存在**：
     * 只断言前者的话，留一个双字段“兼容”也能过，歧义就永久留下了。
     */
    @Test
    void doneAndMetaUseSameMessageIdFieldName() {
        AiStreamSnapshot snapshot = new AiStreamSnapshot(
                "c1", "u1", "a1", "page_generate", "model-x", "v1",
                1_700_000_000_000L, "stop", null, 0, 0, 0);

        Map<String, Object> meta = builder.meta(snapshot);
        // done() 需要非空的 ParsedResult 与 Usage（它要序列化 result 与 usage 段）；
        // 这里只关心字段名，构造最小对象即可。
        Map<String, Object> done = builder.done(snapshot, "{}",
                ParsedResult.raw("{}", null),
                new AiUsageCalculator.Usage(1, 2, 3, false), false, null, 100L);

        assertThat(meta).containsEntry("messageId", "a1")
                .doesNotContainKey("assistantMessageId");
        assertThat(done).containsEntry("messageId", "a1")
                .doesNotContainKey("assistantMessageId");
    }
}
