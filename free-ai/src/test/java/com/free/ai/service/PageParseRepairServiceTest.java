package com.free.ai.service;
import com.free.ai.service.support.ResultParser;
import com.free.ai.service.impl.PageParseRepairServiceImpl;

import com.free.ai.client.chat.ChatCompletion;
import com.free.ai.client.chat.ChatMessage;
import com.free.ai.client.chat.ChatProvider;
import com.free.ai.config.AiProperties;
import com.free.ai.support.AiJson;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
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
        when(provider.complete(any())).thenReturn(ChatCompletion.builder()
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
        when(provider.complete(any())).thenReturn(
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
        when(provider.complete(any())).thenReturn(ChatCompletion.builder().content("还是不是 JSON").build());

        AiJson aiJson = new AiJson();
        PageParseRepairServiceImpl service = new PageParseRepairServiceImpl(
                properties, provider, new ResultParser(aiJson), aiJson);

        assertThat(service.repair("这不是 JSON", List.of())).isNull();
    }
}
