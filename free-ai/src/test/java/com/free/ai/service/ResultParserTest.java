package com.free.ai.service;
import com.free.ai.service.support.ParsedResult;
import com.free.ai.service.support.ResultParser;

import com.free.ai.support.AiJson;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ResultParserTest {

    private final AiJson aiJson = new AiJson();
    private final ResultParser parser = new ResultParser(aiJson);

    @Test
    void parsesEnvelopeInsideCodeFence() {
        String content = """
                ```json
                {"type":"full","schema":{"pageId":"1","elements":[],"elementsMap":{}},"explanation":"生成了标题","warnings":[]}
                ```
                """;
        ParsedResult result = parser.parse(content, 1024 * 1024);
        assertThat(result.isParseOk()).isTrue();
        assertThat(result.getType()).isEqualTo("full");
        assertThat(result.getSchema().get("pageId").asText()).isEqualTo("1");
        assertThat(result.getExplanation()).isEqualTo("生成了标题");
        assertThat(result.getSchemaHash()).hasSize(16);
    }

    @Test
    void parsesEnvelopeWithBom() {
        String content = "\uFEFF{\"type\":\"full\",\"schema\":{\"pageId\":\"2\",\"elements\":[],\"elementsMap\":{}}}";
        ParsedResult result = parser.parse(content, 1024);
        assertThat(result.isParseOk()).isTrue();
        assertThat(result.getSchema().get("pageId").asText()).isEqualTo("2");
    }

    @Test
    void salvagesMissingClosingBrace() {
        String content = "{\"type\":\"full\",\"schema\":{\"pageId\":\"3\",\"elements\":[],\"elementsMap\":{}}";
        ParsedResult result = parser.parse(content, 1024);
        assertThat(result.isParseOk()).isTrue();
        assertThat(result.getSchema().get("pageId").asText()).isEqualTo("3");
    }

    @Test
    void extractsJsonWithPrefixAndSuffix() {
        ParsedResult result = parser.parse(
                "好的，结果如下：{\"type\":\"full\",\"schema\":{\"elements\":[]}} 希望有帮助", 1024);
        assertThat(result.isParseOk()).isTrue();
        assertThat(result.getType()).isEqualTo("full");
    }

    @Test
    void parsesDoubleEncodedContent() {
        String inner = "{\"type\":\"full\",\"schema\":{\"elements\":[]}}";
        String doubleEncoded = aiJson.write(inner);
        ParsedResult result = parser.parse(doubleEncoded, 1024);
        assertThat(result.isParseOk()).isTrue();
        assertThat(result.getType()).isEqualTo("full");
    }

    @Test
    void wrapsRawPageSchema() {
        ParsedResult result = parser.parse("{\"pageId\":\"9\",\"elements\":[],\"elementsMap\":{}}", 1024);
        assertThat(result.isParseOk()).isTrue();
        assertThat(result.getType()).isEqualTo("full");
        assertThat(result.getWarnings()).anyMatch(w -> w.contains("直接返回 PageSchema"));
    }

    @Test
    void returnsRawOnInvalidJson() {
        ParsedResult result = parser.parse("这不是 JSON", 1024);
        assertThat(result.isParseOk()).isFalse();
        assertThat(result.getType()).isEqualTo("raw");
        assertThat(result.getRawContent()).isEqualTo("这不是 JSON");
    }

    @Test
    void toJsonMarksResultUntrusted() {
        ParsedResult result = parser.parse("{\"type\":\"full\",\"schema\":{\"elements\":[]}}", 1024);
        var node = result.toJson(aiJson);
        assertThat(node.get("validated").asBoolean()).isFalse();
        assertThat(node.get("parseOk").asBoolean()).isTrue();
        assertThat(node.get("schema").isObject()).isTrue();
    }

    @Test
    void warnsWhenSchemaTooLarge() {
        ParsedResult result = parser.parse("{\"type\":\"full\",\"schema\":{\"elements\":[]}}", 10);
        assertThat(result.getWarnings()).anyMatch(w -> w.contains("字节上限"));
    }

    @Test
    void parsesStructuredObjectDirectly() {
        String content = """
                {"api":{"name":"设备列表","method":"GET","url":"/devices"},"explanation":"生成了接口"}
                """;
        ParsedResult result = parser.parseStructured(content, 1024 * 1024);
        assertThat(result.isParseOk()).isTrue();
        assertThat(result.getType()).isEqualTo("full");
        assertThat(result.getSchema().isObject()).isTrue();
        assertThat(result.getSchema().get("api").get("name").asText()).isEqualTo("设备列表");
        assertThat(result.getExplanation()).isEqualTo("生成了接口");
    }

    @Test
    void parsesStructuredArrayForMockData() {
        String content = "好的：```json\n[{\"id\":\"dev_001\"},{\"id\":\"dev_002\"}]\n```";
        ParsedResult result = parser.parseStructured(content, 1024 * 1024);
        assertThat(result.isParseOk()).isTrue();
        assertThat(result.getSchema().isArray()).isTrue();
        assertThat(result.getSchema()).hasSize(2);
        assertThat(result.getSchemaBytes()).isGreaterThan(0);
    }

    @Test
    void unwrapsStructuredEnvelope() {
        String content = """
                {"type":"full","schema":{"items":[{"targetId":"t1","value":"标题"}]},"explanation":"生成了文案"}
                """;
        ParsedResult result = parser.parseStructured(content, 1024 * 1024);
        assertThat(result.isParseOk()).isTrue();
        assertThat(result.getSchema().get("items")).hasSize(1);
        assertThat(result.getExplanation()).isEqualTo("生成了文案");
    }

    @Test
    void keepsBusinessSchemaFieldInStructuredData() {
        // Mock 数据里恰好有 schema 业务字段时，不能误当成信封解包
        String content = "{\"schema\":\"device\",\"data\":[1,2]}";
        ParsedResult result = parser.parseStructured(content, 1024 * 1024);
        assertThat(result.isParseOk()).isTrue();
        assertThat(result.getSchema().get("schema").asText()).isEqualTo("device");
    }
}
