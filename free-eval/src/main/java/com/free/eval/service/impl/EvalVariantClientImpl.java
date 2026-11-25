package com.free.eval.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.eval.service.EvalVariantClient;
import com.free.eval.support.EvalJson;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 变体状态与 A/B 裁决的调用实现。
 * <p>
 * 与生成客户端共用同一个 {@code lb://free-ai} WebClient：这两组接口都在 free-ai 上，
 * 没必要为它们各配一个连接池。
 */
@Slf4j
@Service
public class EvalVariantClientImpl implements EvalVariantClient {

    private final WebClient webClient;
    private final EvalJson evalJson;
    private final Duration timeout;
    private final String username;
    private final String userId;

    public EvalVariantClientImpl(
            @Qualifier("evalAiWebClient") WebClient webClient,
            EvalJson evalJson,
            @Value("${eval.ai.generate-timeout:300s}") Duration timeout,
            @Value("${eval.ai.username:admin}") String username,
            @Value("${eval.ai.user-id:1}") String userId) {
        this.webClient = webClient;
        this.evalJson = evalJson;
        this.timeout = timeout;
        this.username = username;
        this.userId = userId;
    }

    @Override
    public Map<String, Object> decide(String variantId, String action, String evalRunId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", variantId);
        body.put("action", action);
        JsonNode payload = post("/api/ai/eval/variant/decide", body, evalRunId);
        int code = payload == null ? -1 : payload.path("code").asInt(-1);
        if (code != 0) {
            String message = payload == null ? "无响应" : payload.path("message").asText("");
            throw new IllegalStateException("decide(" + action + ") 失败：code=" + code + " " + message);
        }
        return toMap(payload.path("data"));
    }

    @Override
    public Map<String, Object> abResult(Map<String, Object> body, String evalRunId) {
        JsonNode payload = post("/api/ai/eval/variant/ab-result", body, evalRunId);
        int code = payload == null ? -1 : payload.path("code").asInt(-1);
        if (code != 0) {
            String message = payload == null ? "无响应" : payload.path("message").asText("");
            throw new IllegalStateException("ab-result 失败：code=" + code + " " + message);
        }
        return toMap(payload.path("data"));
    }

    private JsonNode post(String uri, Map<String, Object> body, String evalRunId) {
        String raw = webClient.post()
                .uri(uri)
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .header("X-User-Id", userId)
                .header("X-Username", username)
                .header("X-Eval-Run-Id", evalRunId == null ? "" : evalRunId)
                .bodyValue(body)
                .retrieve()
                .bodyToMono(String.class)
                .block(timeout);
        return evalJson.tryRead(raw);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> toMap(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return Map.of();
        }
        return evalJson.mapper().convertValue(node, Map.class);
    }
}
