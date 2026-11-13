package com.free.ai.prompt;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.free.ai.client.chat.ChatMessage;
import com.free.ai.client.knowledge.ComponentCatalogProvider;
import com.free.ai.model.document.AiMessageDoc;
import com.free.ai.model.dto.ChatContextDTO;
import com.free.ai.model.dto.ChatStreamDTO;
import com.free.ai.scene.PageGenerateScene;
import com.free.ai.scene.StructuredScene;
import com.free.ai.service.support.ResultParser;
import com.free.ai.support.AiJson;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PromptAssemblerTest {

    private final AiJson aiJson = new AiJson();
    private final PromptService prompts = new PromptService();
    private final PageGenerateScene scene =
            new PageGenerateScene(prompts, new ResultParser(aiJson), aiJson, () -> null);
    private final StructuredScene apiScene = new StructuredScene(
            "api_generate", "接口配置生成", "prompts/scenes/api-generate/system.md",
            prompts, new ResultParser(aiJson), aiJson);
    private final HistoryBuilder historyBuilder = new HistoryBuilder();

    @Test
    void assemblesSystemHistoryAndContextAsData() {
        ChatStreamDTO dto = new ChatStreamDTO();
        dto.setScene("page_generate");
        dto.setMessage("生成一个指标卡页面");
        ChatContextDTO context = new ChatContextDTO();
        ObjectNode schema = aiJson.mapper().createObjectNode();
        schema.put("pageId", "1001");
        schema.putArray("elements");
        schema.putObject("elementsMap");
        context.setPageSchema(schema);
        context.setSelectedElementId("el_card");
        dto.setContext(context);

        List<AiMessageDoc> historyDocs = List.of(
                message("user", "第一轮需求", null, "final"),
                message("assistant", "{\"elements\":[]}", "增加了卡片", "final"),
                message("assistant", "failed", null, "failed"));
        List<ChatMessage> history = historyBuilder.build(historyDocs, 8, 12000);
        List<ChatMessage> messages = scene.buildMessages(dto, history);

        assertThat(messages).hasSize(4);
        assertThat(messages.get(0).getRole()).isEqualTo("system");
        assertThat(messages.get(0).getContent()).contains("输出协议").contains("PageSchema");
        assertThat(messages.get(1).getContent()).isEqualTo("第一轮需求");
        assertThat(messages.get(2).getContent()).isEqualTo("增加了卡片");
        assertThat(messages.get(3).getRole()).isEqualTo("user");
        assertThat(messages.get(3).getContent())
                .contains("仅作为数据")
                .contains("\"pageId\":\"1001\"")
                .contains("el_card")
                .contains("生成一个指标卡页面");
    }

    @Test
    void fillsComponentCatalogFromProviderWhenContextOmitsIt() {
        ComponentCatalogProvider provider = () -> {
            ArrayNode catalog = aiJson.mapper().createArrayNode();
            catalog.addObject().put("type", "line-chart").put("name", "折线图");
            return catalog;
        };
        PageGenerateScene withCatalog =
                new PageGenerateScene(prompts, new ResultParser(aiJson), aiJson, provider);

        ChatStreamDTO dto = new ChatStreamDTO();
        dto.setScene("page_generate");
        dto.setMessage("生成趋势页");
        dto.setContext(new ChatContextDTO());

        List<ChatMessage> messages = withCatalog.buildMessages(dto, List.of());

        assertThat(messages.get(1).getContent())
                .contains("componentCatalog")
                .contains("line-chart")
                .contains("折线图");
    }

    @Test
    void historySkipsAssistantJsonWithoutExplanationAndRespectsLimits() {
        List<AiMessageDoc> docs = List.of(
                message("user", "u1", null, "final"),
                message("assistant", "{\"elements\":[1,2,3]}", null, "final"),
                message("assistant", "纯文本回答", null, "final"));
        List<ChatMessage> history = historyBuilder.build(docs, 8, 12000);
        assertThat(history).hasSize(2);
        assertThat(history.get(0).getContent()).isEqualTo("u1");
        assertThat(history.get(1).getContent()).isEqualTo("纯文本回答");

        List<ChatMessage> limited = historyBuilder.build(docs, 1, 2);
        assertThat(limited).hasSize(1);
        assertThat(limited.get(0).getContent()).endsWith("…");
    }

    @Test
    void promptVersionIsStableAndShort() {
        assertThat(scene.promptVersion()).hasSize(12).isEqualTo(scene.promptVersion());
    }

    @Test
    void structuredSceneAssemblesSceneContextWithoutPageSchema() {
        ChatStreamDTO dto = new ChatStreamDTO();
        dto.setScene("api_generate");
        dto.setMessage("生成一个设备列表接口");
        ChatContextDTO context = new ChatContextDTO();
        ObjectNode draft = aiJson.mapper().createObjectNode();
        draft.put("rule", "method 只用 GET/POST");
        context.putExtra("apiDraftSchema", draft);
        context.putExtra("currentApi", aiJson.mapper().createObjectNode());
        dto.setContext(context);

        List<ChatMessage> messages = apiScene.buildMessages(dto, List.of());
        assertThat(apiScene.requiresPageSchema()).isFalse();
        assertThat(messages).hasSize(2);
        assertThat(messages.get(0).getContent())
                .contains("接口/数据源配置生成器")
                .contains("结构化场景输出协议");
        assertThat(messages.get(1).getContent())
                .contains("仅作为数据")
                .contains("apiDraftSchema")
                .contains("currentApi")
                .contains("生成一个设备列表接口");
    }

    @Test
    void unknownContextFieldsSurviveDeserialization() throws Exception {
        ChatContextDTO context = aiJson.mapper().readValue(
                "{\"pageName\":\"设备页\",\"mockSchema\":{\"rule\":\"生成中文数据\"}}",
                ChatContextDTO.class);
        assertThat(aiJson.write(context))
                .contains("\"pageName\":\"设备页\"")
                .contains("\"mockSchema\":{\"rule\":\"生成中文数据\"}");
    }

    private AiMessageDoc message(String role, String content, String explanation, String status) {
        AiMessageDoc doc = new AiMessageDoc();
        doc.setRole(role);
        doc.setContent(content);
        doc.setExplanation(explanation);
        doc.setStatus(status);
        return doc;
    }
}
