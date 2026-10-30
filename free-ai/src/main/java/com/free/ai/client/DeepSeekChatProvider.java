package com.free.ai.client;

import com.free.ai.config.AiProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;

import java.util.LinkedHashMap;
import java.util.Map;

@Component
@RequiredArgsConstructor
public class DeepSeekChatProvider implements ChatProvider {

    private static final ParameterizedTypeReference<ServerSentEvent<String>> SSE_TYPE =
            new ParameterizedTypeReference<>() {
            };

    private final WebClient aiWebClient;
    private final AiProperties properties;
    private final DeepSeekChunkParser chunkParser;

    @Override
    public Flux<ChatChunk> stream(ChatRequest request) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", request.getModel());
        body.put("messages", request.getMessages());
        body.put("stream", true);
        body.put("stream_options", Map.of("include_usage", true));
        if (request.getTemperature() != null) {
            body.put("temperature", request.getTemperature());
        }
        if (request.getMaxTokens() != null) {
            body.put("max_tokens", request.getMaxTokens());
        }
        if (request.isJsonMode()) {
            body.put("response_format", Map.of("type", "json_object"));
        }

        return aiWebClient.post()
                .uri(chatUrl())
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.TEXT_EVENT_STREAM)
                .bodyValue(body)
                .retrieve()
                .onStatus(HttpStatusCode::isError, response -> response.bodyToMono(String.class)
                        .defaultIfEmpty("")
                        .map(errorBody -> new UpstreamException(response.statusCode().value(), errorBody)))
                .bodyToFlux(SSE_TYPE)
                .mapNotNull(event -> chunkParser.parse(event.data()))
                .takeUntil(ChatChunk::isDone);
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
