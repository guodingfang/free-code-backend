package com.free.knowledge.client.embedding;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.knowledge.config.KnowledgeProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 标准 embeddings 客户端。
 * <p>
 * 使用独立的 {@code embeddingRestTemplate} 与独立的 {@code knowledge.embedding.api-key}，
 * 不复用 LLM 凭据；日志与返回值都不包含密钥或响应全文。
 */
@Slf4j
@Component
public class EmbeddingClient {

    private static final int MAX_MESSAGE_CHARS = 200;
    private static final String DEFAULT_PATH = "/embeddings";

    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;
    private final KnowledgeProperties properties;

    public EmbeddingClient(@Qualifier("embeddingRestTemplate") RestTemplate restTemplate,
                           ObjectMapper objectMapper,
                           KnowledgeProperties properties) {
        this.restTemplate = restTemplate;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    /** 总开关是否打开 */
    public boolean isEnabled() {
        return properties.getEmbedding().isEnabled();
    }

    /** 总开关打开且配置了 base-url 才算可用 */
    public boolean isConfigured() {
        return isEnabled() && hasText(properties.getEmbedding().getBaseUrl());
    }

    /**
     * 对单段文本生成向量。
     * <p>
     * 任何异常都转换为失败结果，不向调用方抛异常：向量化失败不能阻断文档导入/检索降级。
     */
    public EmbeddingCallResult embed(String text) {
        long started = System.currentTimeMillis();
        KnowledgeProperties.Embedding config = properties.getEmbedding();
        if (!isConfigured()) {
            return EmbeddingCallResult.failure("embedding 未启用或未配置 base-url", started);
        }
        if (!hasText(text)) {
            return EmbeddingCallResult.failure("embedding 输入为空", started);
        }
        String baseUrl = config.getBaseUrl().trim();
        if (!baseUrl.startsWith("http://") && !baseUrl.startsWith("https://")) {
            return EmbeddingCallResult.failure("base-url 必须是 http(s) 地址", started);
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", config.getModel());
        body.put("input", List.of(text));

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (hasText(config.getApiKey())) {
            headers.setBearerAuth(config.getApiKey());
        }

        String url = joinUrl(baseUrl, config.getPath());
        try {
            String response = restTemplate.postForObject(
                    url, new HttpEntity<>(body, headers), String.class);
            return parse(response, started);
        } catch (RestClientException e) {
            log.warn("embedding 调用失败: model={}, error={}", config.getModel(), safeMessage(e));
            return EmbeddingCallResult.failure("上游返回错误：" + safeMessage(e), started);
        } catch (Exception e) {
            log.warn("embedding 响应解析失败: model={}, error={}", config.getModel(), safeMessage(e));
            return EmbeddingCallResult.failure("响应解析失败：" + safeMessage(e), started);
        }
    }

    /**
     * 批量生成向量，供 embed 任务使用。
     * <p>
     * 标准 embeddings 接口按 {@code data[].index} 对应输入顺序；这里按 index 重排，
     * 缺失或数量不一致时整批失败（调用方把所有块标记 failed 后重试）。
     */
    public EmbeddingBatchResult embedBatch(List<String> texts) {
        long started = System.currentTimeMillis();
        KnowledgeProperties.Embedding config = properties.getEmbedding();
        if (!isConfigured()) {
            return EmbeddingBatchResult.failure("embedding 未启用或未配置 base-url", started);
        }
        if (texts == null || texts.isEmpty()) {
            return EmbeddingBatchResult.failure("embedding 输入为空", started);
        }
        for (String text : texts) {
            if (!hasText(text)) {
                return EmbeddingBatchResult.failure("embedding 输入包含空文本", started);
            }
        }
        String baseUrl = config.getBaseUrl().trim();
        if (!baseUrl.startsWith("http://") && !baseUrl.startsWith("https://")) {
            return EmbeddingBatchResult.failure("base-url 必须是 http(s) 地址", started);
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", config.getModel());
        body.put("input", texts);

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (hasText(config.getApiKey())) {
            headers.setBearerAuth(config.getApiKey());
        }

        String url = joinUrl(baseUrl, config.getPath());
        try {
            String response = restTemplate.postForObject(
                    url, new HttpEntity<>(body, headers), String.class);
            return parseBatch(response, texts.size(), started);
        } catch (RestClientException e) {
            log.warn("embedding 批量调用失败: model={}, size={}, error={}",
                    config.getModel(), texts.size(), safeMessage(e));
            return EmbeddingBatchResult.failure("上游返回错误：" + safeMessage(e), started);
        } catch (Exception e) {
            log.warn("embedding 批量响应解析失败: model={}, size={}, error={}",
                    config.getModel(), texts.size(), safeMessage(e));
            return EmbeddingBatchResult.failure("响应解析失败：" + safeMessage(e), started);
        }
    }

    private EmbeddingBatchResult parseBatch(String response, int expected, long started) throws Exception {
        if (!hasText(response)) {
            return EmbeddingBatchResult.failure("上游返回空响应", started);
        }
        JsonNode root = objectMapper.readTree(response);
        JsonNode data = root.path("data");
        if (!data.isArray() || data.size() != expected) {
            return EmbeddingBatchResult.failure(
                    "响应数量不一致：期望 " + expected + "，实际 " + data.size(), started);
        }
        List<List<Double>> vectors = new ArrayList<>(expected);
        for (int i = 0; i < expected; i++) {
            vectors.add(null);
        }
        int dimension = 0;
        for (JsonNode item : data) {
            int index = item.path("index").asInt(-1);
            if (index < 0 || index >= expected) {
                return EmbeddingBatchResult.failure("响应缺少合法的 data[].index", started);
            }
            JsonNode vector = item.path("embedding");
            if (!vector.isArray() || vector.isEmpty()) {
                return EmbeddingBatchResult.failure("响应缺少 data[].embedding", started);
            }
            List<Double> values = new ArrayList<>(vector.size());
            for (JsonNode node : vector) {
                if (!node.isNumber()) {
                    return EmbeddingBatchResult.failure("embedding 向量包含非数值元素", started);
                }
                values.add(node.asDouble());
            }
            if (dimension == 0) {
                dimension = values.size();
            } else if (dimension != values.size()) {
                return EmbeddingBatchResult.failure("同批向量维度不一致", started);
            }
            vectors.set(index, values);
        }
        if (vectors.contains(null)) {
            return EmbeddingBatchResult.failure("响应缺少部分向量", started);
        }
        return new EmbeddingBatchResult(true, vectors, dimension,
                System.currentTimeMillis() - started, null);
    }

    private EmbeddingCallResult parse(String response, long started) throws Exception {
        if (!hasText(response)) {
            return EmbeddingCallResult.failure("上游返回空响应", started);
        }
        JsonNode root = objectMapper.readTree(response);
        JsonNode data = root.path("data");
        if (!data.isArray() || data.isEmpty()) {
            return EmbeddingCallResult.failure("响应缺少 data[0].embedding", started);
        }
        JsonNode vector = data.get(0).path("embedding");
        if (!vector.isArray() || vector.isEmpty()) {
            return EmbeddingCallResult.failure("响应缺少 data[0].embedding", started);
        }
        List<Double> values = new ArrayList<>(vector.size());
        for (JsonNode node : vector) {
            if (!node.isNumber()) {
                return EmbeddingCallResult.failure("embedding 向量包含非数值元素", started);
            }
            values.add(node.asDouble());
        }
        return new EmbeddingCallResult(true, values, values.size(),
                System.currentTimeMillis() - started, null);
    }

    private String joinUrl(String baseUrl, String path) {
        String base = baseUrl;
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        String suffix = hasText(path) ? path.trim() : DEFAULT_PATH;
        if (!suffix.startsWith("/")) {
            suffix = "/" + suffix;
        }
        return base + suffix;
    }

    private String safeMessage(Exception e) {
        String message = e.getMessage();
        if (message == null || message.isBlank()) {
            return e.getClass().getSimpleName();
        }
        return message.length() <= MAX_MESSAGE_CHARS
                ? message
                : message.substring(0, MAX_MESSAGE_CHARS) + "…";
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    /**
     * 单次 embedding 调用结果。
     *
     * @param vector    向量；失败时为空列表
     * @param dimension 实际维度；失败时为 0
     * @param message   失败原因（脱敏、可直接展示）
     */
    public record EmbeddingCallResult(boolean success, List<Double> vector, int dimension,
                                      long latencyMs, String message) {

        public static EmbeddingCallResult failure(String message, long started) {
            return new EmbeddingCallResult(false, List.of(), 0,
                    System.currentTimeMillis() - started, message);
        }
    }

    /**
     * 批量 embedding 调用结果。
     *
     * @param vectors 与输入顺序一一对应的向量；失败时为空列表
     */
    public record EmbeddingBatchResult(boolean success, List<List<Double>> vectors, int dimension,
                                       long latencyMs, String message) {

        public static EmbeddingBatchResult failure(String message, long started) {
            return new EmbeddingBatchResult(false, List.of(), 0,
                    System.currentTimeMillis() - started, message);
        }
    }
}
