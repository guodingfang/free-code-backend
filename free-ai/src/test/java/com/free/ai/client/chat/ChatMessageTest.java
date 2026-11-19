package com.free.ai.client.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 多模态消息的序列化形态：这是「图片能不能真的发到上游」的核心契约，
 * 一旦 content 形状不对，上游会直接 400，而单测跑不到那条路径。
 */
class ChatMessageTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void plainTextContentSerializesAsString() throws Exception {
        JsonNode node = mapper.readTree(mapper.writeValueAsString(ChatMessage.user("你好")));

        assertThat(node.get("role").asText()).isEqualTo("user");
        // 纯文本必须还是 String，不能变成数组 —— 否则存量调用全坏
        assertThat(node.get("content").isTextual()).isTrue();
        assertThat(node.get("content").asText()).isEqualTo("你好");
    }

    @Test
    void multimodalContentSerializesAsOpenAiArray() throws Exception {
        Map<String, Object> imageUrl = new LinkedHashMap<>();
        imageUrl.put("url", "data:image/png;base64,AAA");
        Map<String, Object> imagePart = new LinkedHashMap<>();
        imagePart.put("type", "image_url");
        imagePart.put("image_url", imageUrl);

        ChatMessage message = ChatMessage.userWithImages("按这张图生成页面", List.of(imagePart));
        JsonNode node = mapper.readTree(mapper.writeValueAsString(message));

        JsonNode content = node.get("content");
        assertThat(content.isArray()).isTrue();
        assertThat(content).hasSize(2);
        assertThat(content.get(0).get("type").asText()).isEqualTo("text");
        assertThat(content.get(0).get("text").asText()).isEqualTo("按这张图生成页面");
        assertThat(content.get(1).get("type").asText()).isEqualTo("image_url");
        assertThat(content.get(1).get("image_url").get("url").asText())
                .isEqualTo("data:image/png;base64,AAA");
    }

    @Test
    void textOnlyMultimodalOmitsTextPart() throws Exception {
        Map<String, Object> imagePart = Map.of("type", "image_url",
                "image_url", Map.of("url", "data:image/png;base64,AAA"));

        ChatMessage message = ChatMessage.userWithImages("   ", List.of(imagePart));
        JsonNode content = mapper.readTree(mapper.writeValueAsString(message)).get("content");

        assertThat(content).hasSize(1);
        assertThat(content.get(0).get("type").asText()).isEqualTo("image_url");
    }

    @Test
    void emptyEverythingFallsBackToEmptyString() throws Exception {
        ChatMessage message = ChatMessage.userWithImages(null, List.of());
        JsonNode content = mapper.readTree(mapper.writeValueAsString(message)).get("content");

        assertThat(content.isTextual()).isTrue();
        assertThat(content.asText()).isEmpty();
    }

    @Test
    void textReturnsConcatenatedTextPartsOnly() {
        Map<String, Object> imagePart = Map.of("type", "image_url",
                "image_url", Map.of("url", "data:image/png;base64,AAA"));

        ChatMessage message = ChatMessage.userWithImages("正文", List.of(imagePart));

        // text() 只能是文字部分：图片是 base64，绝不能进日志或断言
        assertThat(message.text()).isEqualTo("正文");
        assertThat(message.hasImages()).isTrue();
    }

    @Test
    void plainMessageHasNoImages() {
        ChatMessage message = ChatMessage.user("纯文本");

        assertThat(message.text()).isEqualTo("纯文本");
        assertThat(message.hasImages()).isFalse();
    }

    @Test
    void nullContentTextIsNull() {
        ChatMessage message = new ChatMessage("user", null);

        assertThat(message.text()).isNull();
        assertThat(message.hasImages()).isFalse();
    }

    @Test
    void existingFactoriesKeepWorking() throws Exception {
        assertThat(ChatMessage.system("s").text()).isEqualTo("s");
        assertThat(ChatMessage.assistant("a").text()).isEqualTo("a");
        assertThat(ChatMessage.user("u").text()).isEqualTo("u");
        // 三参数构造（HistoryBuilder 用）仍然兼容
        assertThat(new ChatMessage("user", "历史").text()).isEqualTo("历史");
    }
}
