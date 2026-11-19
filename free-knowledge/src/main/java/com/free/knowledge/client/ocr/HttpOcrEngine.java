package com.free.knowledge.client.ocr;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.knowledge.config.KnowledgeProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 调用独立 Python 服务 {@code free-ocr} 的 OCR 引擎实现。
 * <p>
 * 与 embedding 同构：独立 RestTemplate（不加 {@code @LoadBalanced}）、独立凭据、
 * 失败一律映射为业务码而不是 5000。接口契约见 free-ocr 的 README：
 * <pre>
 * POST /ocr   {image(base64), format, lang, return_bbox}
 *              -> {engine, engineVersion, model, text, confidence, lines[], blocks[], durationMs}
 * GET  /health、GET /version
 * </pre>
 */
@Slf4j
@Component
public class HttpOcrEngine implements OcrEngine {

    private static final int MAX_MESSAGE_CHARS = 200;
    /** 引擎版本这类信息变化很慢，缓存 60s 足够，且避免每页都多一次 HTTP */
    private static final long INFO_TTL_MS = 60_000L;

    private final RestTemplate restTemplate;
    private final RestTemplate probeRestTemplate;
    private final ObjectMapper objectMapper;
    private final KnowledgeProperties properties;

    private volatile OcrEngineInfo cachedInfo;
    private volatile long cachedInfoAt;

    public HttpOcrEngine(@Qualifier("ocrRestTemplate") RestTemplate restTemplate,
                         @Qualifier("ocrProbeRestTemplate") RestTemplate probeRestTemplate,
                         ObjectMapper objectMapper,
                         KnowledgeProperties properties) {
        this.restTemplate = restTemplate;
        this.probeRestTemplate = probeRestTemplate;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    @Override
    public boolean isEnabled() {
        return properties.getOcr().isEnabled();
    }

    @Override
    public boolean isConfigured() {
        String baseUrl = properties.getOcr().getBaseUrl();
        return isEnabled()
                && baseUrl != null
                && !baseUrl.isBlank()
                && (baseUrl.startsWith("http://") || baseUrl.startsWith("https://"));
    }

    @Override
    public OcrEngineInfo info() {
        long now = System.currentTimeMillis();
        OcrEngineInfo cached = cachedInfo;
        if (cached != null && now - cachedInfoAt < INFO_TTL_MS) {
            return cached;
        }
        OcrEngineInfo fetched = fetchInfo();
        cachedInfo = fetched;
        cachedInfoAt = now;
        return fetched;
    }

    @Override
    public OcrHealth health() {
        if (!isConfigured()) {
            return OcrHealth.unreachable(unavailableReason());
        }
        try {
            String response = probeRestTemplate.getForObject(url("/health"), String.class);
            JsonNode root = readTree(response);
            String status = root.path("status").asText("unknown");
            boolean warmed = root.path("warmed").asBoolean(false);
            String engine = textOrNull(root, "engine");
            String model = textOrNull(root, "model");
            String detail = textOrNull(root, "detail");
            boolean reachable = warmed || "ok".equals(status);
            return new OcrHealth(reachable, status, engine, model,
                    reachable ? null : nonBlank(detail, "OCR 服务未就绪：" + status));
        } catch (RestClientResponseException e) {
            JsonNode root = tryReadTree(e.getResponseBodyAsString());
            String status = root.path("status").asText("http-" + e.getStatusCode().value());
            String detail = textOrNull(root, "detail");
            return new OcrHealth(false, status, textOrNull(root, "engine"), textOrNull(root, "model"),
                    nonBlank(detail, "OCR 服务未就绪：HTTP " + e.getStatusCode().value()));
        } catch (RestClientException e) {
            return OcrHealth.unreachable("OCR 服务不可达：" + safeMessage(e));
        } catch (Exception e) {
            return OcrHealth.unreachable("OCR 服务响应解析失败：" + safeMessage(e));
        }
    }

    @Override
    public OcrResult recognize(byte[] image, String imageFormat, OcrOptions options) {
        if (!isConfigured()) {
            throw new BusinessException(ResultCode.OCR_UNAVAILABLE, unavailableReason());
        }
        if (image == null || image.length == 0) {
            throw new BusinessException(ResultCode.OCR_UPSTREAM, "OCR 输入为空");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("image", Base64.getEncoder().encodeToString(image));
        body.put("format", imageFormat);
        body.put("lang", options == null ? properties.getOcr().getLang() : options.lang());
        body.put("return_bbox", options == null || options.returnBbox());

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        String apiKey = properties.getOcr().getApiKey();
        if (apiKey != null && !apiKey.isBlank()) {
            headers.set("X-Internal-Token", apiKey);
        }
        try {
            String response = restTemplate.postForObject(
                    url(properties.getOcr().getPath()), new HttpEntity<>(body, headers), String.class);
            return parseResult(response);
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            log.warn("OCR 上游返回错误: status={}, body={}", status,
                    abbreviate(e.getResponseBodyAsString()));
            throw new BusinessException(ResultCode.OCR_UPSTREAM, upstreamMessage(status));
        } catch (RestClientException e) {
            log.warn("OCR 调用失败: error={}", safeMessage(e));
            throw new BusinessException(ResultCode.OCR_UPSTREAM, "OCR 服务不可用：" + safeMessage(e));
        }
    }

    private OcrResult parseResult(String response) {
        if (response == null || response.isBlank()) {
            throw new BusinessException(ResultCode.OCR_UPSTREAM, "OCR 服务返回空响应");
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(response);
        } catch (Exception e) {
            throw new BusinessException(ResultCode.OCR_UPSTREAM,
                    "OCR 响应解析失败：" + safeMessage(e));
        }
        String text = root.path("text").asText("");
        double confidence = clamp(root.path("confidence").asDouble(0d));
        List<OcrLine> lines = new ArrayList<>();
        JsonNode lineNodes = root.path("lines");
        if (lineNodes.isArray()) {
            for (JsonNode node : lineNodes) {
                String lineText = node.path("text").asText("");
                if (lineText.isBlank()) {
                    continue;
                }
                lines.add(new OcrLine(lineText, clamp(node.path("confidence").asDouble(0d)),
                        readBox(node.path("box"))));
            }
        }
        return new OcrResult(
                text,
                confidence,
                lines,
                textOrNull(root, "engine"),
                textOrNull(root, "model"),
                root.path("durationMs").asLong(0L));
    }

    private List<Integer> readBox(JsonNode node) {
        if (!node.isArray() || node.isEmpty()) {
            return List.of();
        }
        List<Integer> box = new ArrayList<>(node.size());
        for (JsonNode value : node) {
            box.add(value.asInt(0));
        }
        return box;
    }

    private OcrEngineInfo fetchInfo() {
        String fallback = properties.getOcr().getEngine();
        if (!isConfigured()) {
            return OcrEngineInfo.unknown(fallback);
        }
        try {
            String response = probeRestTemplate.getForObject(url("/version"), String.class);
            JsonNode root = readTree(response);
            return new OcrEngineInfo(
                    nonBlank(textOrNull(root, "engine"), fallback),
                    nonBlank(textOrNull(root, "engineVersion"), "unknown"),
                    nonBlank(textOrNull(root, "model"), "unknown"));
        } catch (Exception e) {
            log.debug("OCR /version 探测失败，回退到配置值: {}", safeMessage(e));
            return OcrEngineInfo.unknown(fallback);
        }
    }

    private String unavailableReason() {
        if (!isEnabled()) {
            return "OCR 未启用（knowledge.ocr.enabled=false）";
        }
        String baseUrl = properties.getOcr().getBaseUrl();
        if (baseUrl == null || baseUrl.isBlank()) {
            return "OCR 未配置 base-url（KNOWLEDGE_OCR_BASE_URL）";
        }
        return "OCR base-url 必须是 http(s) 地址";
    }

    private String upstreamMessage(int status) {
        return switch (status) {
            case 413 -> "图片超过 OCR 服务限制（HTTP 413）";
            case 422 -> "OCR 无法解析该图片（HTTP 422）";
            case 429 -> "OCR 并发已满，请稍后重试（HTTP 429）";
            case 503 -> "OCR 引擎未就绪，请稍后重试（HTTP 503）";
            default -> "OCR 服务返回 HTTP " + status;
        };
    }

    private JsonNode readTree(String body) throws Exception {
        if (body == null || body.isBlank()) {
            return objectMapper.createObjectNode();
        }
        return objectMapper.readTree(body);
    }

    private JsonNode tryReadTree(String body) {
        try {
            return readTree(body);
        } catch (Exception e) {
            return objectMapper.createObjectNode();
        }
    }

    private String url(String path) {
        String base = properties.getOcr().getBaseUrl().trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        String suffix = path == null || path.isBlank() ? "/ocr" : path.trim();
        if (!suffix.startsWith("/")) {
            suffix = "/" + suffix;
        }
        return base + suffix;
    }

    private double clamp(double value) {
        if (!Double.isFinite(value)) {
            return 0d;
        }
        return Math.min(1d, Math.max(0d, value));
    }

    private String textOrNull(JsonNode root, String field) {
        JsonNode node = root.path(field);
        if (node.isMissingNode() || node.isNull()) {
            return null;
        }
        String value = node.asText("");
        return value.isBlank() ? null : value;
    }

    private String nonBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private String abbreviate(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        String oneLine = value.replaceAll("\\s+", " ");
        return oneLine.length() <= MAX_MESSAGE_CHARS
                ? oneLine
                : oneLine.substring(0, MAX_MESSAGE_CHARS) + "…";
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
}
