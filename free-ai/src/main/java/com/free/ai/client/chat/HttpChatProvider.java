package com.free.ai.client.chat;

import com.free.ai.config.AiProperties;
import com.free.ai.support.AiJson;
import lombok.RequiredArgsConstructor;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 基于 HTTP + SSE 的通用 Chat Provider。
 * <p>
 * 只依赖 {@code /chat/completions} 的标准请求/响应结构（model / messages / stream / usage），
 * 不绑定具体厂商。切换上游只需调整 {@code ai.provider.base-url}、{@code api-key} 与
 * {@code ai.models.*}，无需改代码。
 */
@Component
@RequiredArgsConstructor
public class HttpChatProvider implements ChatProvider {

    private static final ParameterizedTypeReference<ServerSentEvent<String>> SSE_TYPE =
            new ParameterizedTypeReference<>() {
            };

    private final WebClient aiWebClient;
    private final AiProperties properties;
    private final ChatChunkParser chunkParser;
    private final AiJson aiJson;

    @Override
    public Flux<ChatChunk> stream(ChatRequest request) {
        return aiWebClient.post()
                .uri(chatUrl())
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.TEXT_EVENT_STREAM)
                .bodyValue(body(request, true))
                .retrieve()
                .onStatus(HttpStatusCode::isError, response -> response.bodyToMono(String.class)
                        .defaultIfEmpty("")
                        .map(errorBody -> new UpstreamException(response.statusCode().value(), errorBody)))
                .bodyToFlux(SSE_TYPE)
                .mapNotNull(event -> chunkParser.parse(event.data()))
                .takeUntil(ChatChunk::isDone);
    }

    @Override
    public ChatCompletion complete(ChatRequest request) {
        return complete(request, null);
    }

    @Override
    public ChatCompletion complete(ChatRequest request, Duration timeout) {
        String body = aiWebClient.post()
                .uri(chatUrl())
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .bodyValue(body(request, false))
                .retrieve()
                .onStatus(HttpStatusCode::isError, response -> response.bodyToMono(String.class)
                        .defaultIfEmpty("")
                        .map(errorBody -> new UpstreamException(response.statusCode().value(), errorBody)))
                .bodyToMono(String.class)
                .block(timeout != null ? timeout : completionTimeout());

        if (!StringUtils.hasText(body)) {
            throw new UpstreamException(502, "上游返回空响应");
        }
        com.fasterxml.jackson.databind.JsonNode root = aiJson.tryRead(body);
        if (root == null) {
            throw new UpstreamException(502, "上游返回的不是 JSON");
        }
        com.fasterxml.jackson.databind.JsonNode choice = root.path("choices").path(0);
        com.fasterxml.jackson.databind.JsonNode message = choice.path("message");
        ChatChunk.Usage usage = null;
        com.fasterxml.jackson.databind.JsonNode usageNode = root.path("usage");
        if (usageNode.isObject()) {
            usage = ChatChunk.Usage.builder()
                    .promptTokens(intOrNull(usageNode, "prompt_tokens"))
                    .completionTokens(intOrNull(usageNode, "completion_tokens"))
                    .totalTokens(intOrNull(usageNode, "total_tokens"))
                    .build();
        }
        return ChatCompletion.builder()
                .content(textOrNull(message, "content"))
                .reasoningContent(textOrNull(message, "reasoning_content"))
                .finishReason(textOrNull(choice, "finish_reason"))
                .usage(usage)
                .upstreamModel(textOrNull(root, "model"))
                .build();
    }

    private Map<String, Object> body(ChatRequest request, boolean stream) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", request.getModel());
        body.put("messages", request.getMessages());
        body.put("stream", stream);
        if (stream) {
            body.put("stream_options", Map.of("include_usage", true));
        }
        if (request.getTemperature() != null) {
            body.put("temperature", request.getTemperature());
        }
        if (request.getMaxTokens() != null) {
            body.put("max_tokens", request.getMaxTokens());
        }
        if (request.isJsonMode()) {
            body.put("response_format", Map.of("type", "json_object"));
        }
        return body;
    }

    private Duration completionTimeout() {
        Duration value = properties.getProvider().getStreamTimeout();
        return value != null ? value : Duration.ofMinutes(3);
    }

    private String textOrNull(com.fasterxml.jackson.databind.JsonNode node, String field) {
        com.fasterxml.jackson.databind.JsonNode value = node.get(field);
        return value == null || value.isNull() || !value.isValueNode() ? null : value.asText();
    }

    private Integer intOrNull(com.fasterxml.jackson.databind.JsonNode node, String field) {
        com.fasterxml.jackson.databind.JsonNode value = node.get(field);
        return value == null || !value.isNumber() ? null : value.asInt();
    }

    private String chatUrl() {
        String base = properties.getProvider().getBaseUrl();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        String path = properties.getProvider().getChatPath();
        if (!StringUtils.hasText(path)) {
            path = "/chat/completions";
        }
        if (!path.startsWith("/")) {
            path = "/" + path;
        }
        return base + path;
    }
}
