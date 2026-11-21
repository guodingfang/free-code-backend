package com.free.ai.service;
import com.free.ai.service.support.ResultParser;
import com.free.ai.service.impl.PageParseRepairServiceImpl;

import com.free.ai.client.chat.ChatCompletion;
import com.free.ai.client.chat.ChatMessage;
import com.free.ai.client.chat.ChatProvider;
import com.free.ai.config.AiProperties;
import com.free.ai.support.AiJson;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PageParseRepairServiceTest {

    @Test
    void repairsInvalidJsonWithCompletion() {
        AiProperties properties = new AiProperties();
        AiProperties.SceneOptions options = new AiProperties.SceneOptions();
        options.setModel("test-model");
        options.setMaxTokens(1024);
        properties.getScenes().put("page_repair", options);

        ChatProvider provider = mock(ChatProvider.class);
        when(provider.complete(any(), any())).thenReturn(ChatCompletion.builder()
                .content("{\"type\":\"full\",\"schema\":{\"pageId\":\"1\",\"elements\":[],\"elementsMap\":{}}}")
                .build());

        AiJson aiJson = new AiJson();
        PageParseRepairServiceImpl service = new PageParseRepairServiceImpl(
                properties, provider, new ResultParser(aiJson), aiJson);

        PageParseRepairService.RepairOutcome outcome = service.repair("这不是 JSON", List.of("bad"));

        assertThat(outcome).isNotNull();
        assertThat(outcome.parsed().isParseOk()).isTrue();
        assertThat(outcome.parsed().getSchema().get("pageId").asText()).isEqualTo("1");
    }

    @Test
    void regeneratesWhenRepairStillInvalid() {
        AiProperties properties = new AiProperties();
        AiProperties.SceneOptions options = new AiProperties.SceneOptions();
        options.setModel("test-model");
        properties.getScenes().put("page_repair", options);

        ChatProvider provider = mock(ChatProvider.class);
        when(provider.complete(any(), any())).thenReturn(
                ChatCompletion.builder().content("还是不是 JSON").build(),
                ChatCompletion.builder()
                        .content("{\"type\":\"full\",\"schema\":{\"pageId\":\"2\",\"elements\":[],\"elementsMap\":{}}}")
                        .build());

        AiJson aiJson = new AiJson();
        PageParseRepairServiceImpl service = new PageParseRepairServiceImpl(
                properties, provider, new ResultParser(aiJson), aiJson);

        PageParseRepairService.RepairOutcome outcome = service.repair(
                "这不是 JSON", List.of(), List.of(ChatMessage.user("做一个页面")));

        assertThat(outcome).isNotNull();
        assertThat(outcome.parsed().getSchema().get("pageId").asText()).isEqualTo("2");
    }

    @Test
    void returnsNullWhenModelStillInvalid() {
        AiProperties properties = new AiProperties();
        AiProperties.SceneOptions options = new AiProperties.SceneOptions();
        options.setModel("test-model");
        properties.getScenes().put("page_repair", options);

        ChatProvider provider = mock(ChatProvider.class);
        when(provider.complete(any(), any())).thenReturn(ChatCompletion.builder().content("还是不是 JSON").build());

        AiJson aiJson = new AiJson();
        PageParseRepairServiceImpl service = new PageParseRepairServiceImpl(
                properties, provider, new ResultParser(aiJson), aiJson);

        assertThat(service.repair("这不是 JSON", List.of())).isNull();
    }

    /**
     * 修复调用必须带上「剩余预算」，而不是让 provider 用自己的整体超时。
     * <p>
     * 这是踩过的坑：修复用的是与 SSE 总超时同量级的超时，
     * 一次慢修复就把整条流顶到 240s 超时、前端一个事件都收不到。
     */
    @Test
    void passesRemainingBudgetToProvider() {
        AiProperties properties = new AiProperties();
        AiProperties.SceneOptions options = new AiProperties.SceneOptions();
        options.setModel("test-model");
        properties.getScenes().put("page_repair", options);

        ChatProvider provider = mock(ChatProvider.class);
        when(provider.complete(any(), any())).thenReturn(ChatCompletion.builder()
                .content("{\"type\":\"full\",\"schema\":{\"pageId\":\"3\",\"elements\":[],\"elementsMap\":{}}}")
                .build());

        AiJson aiJson = new AiJson();
        PageParseRepairServiceImpl service = new PageParseRepairServiceImpl(
                properties, provider, new ResultParser(aiJson), aiJson);

        service.repair("这不是 JSON", List.of("bad"), null, Duration.ofSeconds(45));

        ArgumentCaptor<Duration> timeout = ArgumentCaptor.forClass(Duration.class);
        verify(provider).complete(any(), timeout.capture());
        // 45s 预算下，下传的超时必须不超过它（且不小于最小下限）
        assertThat(timeout.getValue()).isNotNull();
        assertThat(timeout.getValue().toSeconds())
                .isGreaterThanOrEqualTo(1L)
                .isLessThanOrEqualTo(45L);
    }

    /**
     * 预算耗尽时不再发起「重新生成」：发起了也会超时，只白烧 token。
     */
    @Test
    void skipsRegenerateWhenBudgetExhausted() {
        AiProperties properties = new AiProperties();
        AiProperties.SceneOptions options = new AiProperties.SceneOptions();
        options.setModel("test-model");
        properties.getScenes().put("page_repair", options);

        ChatProvider provider = mock(ChatProvider.class);
        when(provider.complete(any(), any())).thenReturn(ChatCompletion.builder().content("还是不是 JSON").build());

        AiJson aiJson = new AiJson();
        PageParseRepairServiceImpl service = new PageParseRepairServiceImpl(
                properties, provider, new ResultParser(aiJson), aiJson);

        // 1ms 预算：第一次调用已把预算耗尽，不应再有第二次
        service.repair("这不是 JSON", List.of(), List.of(ChatMessage.user("做一个页面")),
                Duration.ofMillis(1));

        verify(provider, times(1)).complete(any(), any());
    }
}
