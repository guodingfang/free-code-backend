package com.free.knowledge.client.qdrant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.knowledge.config.KnowledgeProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Qdrant 派生索引客户端。
 * <p>
 * MySQL 始终是事实源：这里所有失败都只返回 false / 空结果并记录告警，
 * 不抛异常，调用方据此退回 keyword 检索。日志不打印向量与 payload。
 */
@Slf4j
@Component
public class QdrantClient {

    private static final int MAX_MESSAGE_CHARS = 200;

    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;
    private final KnowledgeProperties properties;

    public QdrantClient(@Qualifier("qdrantRestTemplate") RestTemplate restTemplate,
                        ObjectMapper objectMapper,
                        KnowledgeProperties properties) {
        this.restTemplate = restTemplate;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    public boolean isEnabled() {
        return properties.getQdrant().isEnabled();
    }

    public boolean isConfigured() {
        String url = properties.getQdrant().getUrl();
        return isEnabled() && url != null && !url.isBlank()
                && (url.startsWith("http://") || url.startsWith("https://"));
    }

    public String getCollection() {
        return properties.getQdrant().getCollection();
    }

    /**
     * 确保 collection 存在且维度一致；不存在时创建并建 payload 索引。
     * <p>
     * 已存在但维度不同不自动重建（会把线上索引清空），只返回 false 并在日志提示换 collection 名。
     */
    public boolean ensureCollection(int dimension) {
        if (!isConfigured() || dimension <= 0) {
            return false;
        }
        String url = collectionUrl();
        try {
            // 必须走 exchange 带上 api-key；直接 getForEntity 在 Qdrant 开启鉴权时会 401
            String body = exchange(url, HttpMethod.GET, null);
            JsonNode root = objectMapper.readTree(body == null ? "{}" : body);
            int existing = root.path("result").path("config").path("params")
                    .path("vectors").path("size").asInt(0);
            if (existing > 0 && existing != dimension) {
                log.warn("Qdrant collection 维度不一致: collection={}, existing={}, expected={}；"
                                + "请新建带版本号的 collection 并重嵌",
                        getCollection(), existing, dimension);
                return false;
            }
            return true;
        } catch (HttpClientErrorException.NotFound notFound) {
            return createCollection(dimension);
        } catch (Exception e) {
            log.warn("Qdrant collection 检查失败: collection={}, error={}",
                    getCollection(), safeMessage(e));
            return false;
        }
    }

    private boolean createCollection(int dimension) {
        Map<String, Object> body = Map.of(
                "vectors", Map.of("size", dimension, "distance", "Cosine"));
        try {
            exchange(collectionUrl(), HttpMethod.PUT, body);
            log.info("Qdrant collection 已创建: collection={}, dimension={}",
                    getCollection(), dimension);
            createPayloadIndexes();
            return true;
        } catch (Exception e) {
            log.warn("Qdrant collection 创建失败: collection={}, error={}",
                    getCollection(), safeMessage(e));
            return false;
        }
    }

    private void createPayloadIndexes() {
        indexField("moduleId", "integer");
        indexField("documentId", "integer");
        indexField("version", "integer");
        indexField("docType", "keyword");
        indexField("sensitivity", "keyword");
        indexField("docStatus", "keyword");
        indexField("chunkType", "keyword");
        indexField("tags", "keyword");
        indexField("metricCodes", "keyword");
    }

    private void indexField(String field, String schema) {
        try {
            exchange(collectionUrl() + "/index?wait=false", HttpMethod.PUT,
                    Map.of("field_name", field, "field_schema", schema));
        } catch (Exception e) {
            // 索引可能已存在或 Qdrant 版本不接受该 schema，不影响写入与检索，只降级为无索引过滤
            log.debug("Qdrant payload 索引创建失败: field={}, error={}", field, safeMessage(e));
        }
    }

    /** 按 point id upsert；返回 false 表示整批失败。 */
    public boolean upsert(List<QdrantPoint> points) {
        if (!isConfigured() || points == null || points.isEmpty()) {
            return false;
        }
        List<Map<String, Object>> payloadPoints = new ArrayList<>(points.size());
        for (QdrantPoint point : points) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", point.id());
            item.put("vector", point.vector());
            if (point.payload() != null && !point.payload().isEmpty()) {
                item.put("payload", point.payload());
            }
            payloadPoints.add(item);
        }
        try {
            // Qdrant 的 upsert 端点是 PUT；POST /points 是另一组语义（要求 ids），会 400
            exchange(collectionUrl() + "/points?wait=false", HttpMethod.PUT,
                    Map.of("points", payloadPoints));
            return true;
        } catch (Exception e) {
            log.warn("Qdrant 写入失败: collection={}, points={}, error={}",
                    getCollection(), points.size(), safeMessage(e));
            return false;
        }
    }

    /**
     * 向量召回。success=false 表示 Qdrant 不可用（调用方应降级），
     * success=true + 空列表表示确实没有命中。
     */
    public QdrantSearchResult search(List<Double> vector, QdrantFilter filter, int limit) {
        if (!isConfigured() || vector == null || vector.isEmpty() || limit <= 0) {
            return QdrantSearchResult.failure();
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("vector", vector);
        body.put("limit", limit);
        body.put("with_payload", false);
        if (filter != null && !filter.isEmpty()) {
            body.put("filter", filter.toMap());
        }
        try {
            JsonNode root = objectMapper.readTree(
                    exchange(collectionUrl() + "/points/search", HttpMethod.POST, body));
            JsonNode result = root.path("result");
            List<QdrantHit> hits = new ArrayList<>();
            if (result.isArray()) {
                for (JsonNode node : result) {
                    JsonNode idNode = node.path("id");
                    if (!idNode.isNumber() && !idNode.isTextual()) {
                        continue;
                    }
                    long id;
                    try {
                        id = idNode.isNumber() ? idNode.asLong() : Long.parseLong(idNode.asText());
                    } catch (NumberFormatException e) {
                        continue;
                    }
                    hits.add(new QdrantHit(id, node.path("score").asDouble(0)));
                }
            }
            return new QdrantSearchResult(true, hits);
        } catch (Exception e) {
            log.warn("Qdrant 检索失败: collection={}, error={}", getCollection(), safeMessage(e));
            return QdrantSearchResult.failure();
        }
    }

    /** 物理删除某文档某版本的全部 point（切块重建时调用）。 */
    public boolean deleteByDocumentVersion(Long documentId, Integer version) {
        if (documentId == null || version == null) {
            return false;
        }
        QdrantFilter filter = new QdrantFilter()
                .match("documentId", documentId)
                .match("version", version);
        return deleteByFilter(filter);
    }

    /** 删除某文档的全部 point（文档删除时调用）。 */
    public boolean deleteByDocumentId(Long documentId) {
        if (documentId == null) {
            return false;
        }
        return deleteByFilter(new QdrantFilter().match("documentId", documentId));
    }

    private boolean deleteByFilter(QdrantFilter filter) {
        if (!isConfigured() || filter.isEmpty()) {
            return false;
        }
        try {
            exchange(collectionUrl() + "/points/delete?wait=false", HttpMethod.POST,
                    Map.of("filter", filter.toMap()));
            return true;
        } catch (Exception e) {
            log.warn("Qdrant 删除失败: collection={}, error={}", getCollection(), safeMessage(e));
            return false;
        }
    }

    private String exchange(String url, HttpMethod method, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (hasText(properties.getQdrant().getApiKey())) {
            headers.set("api-key", properties.getQdrant().getApiKey());
        }
        ResponseEntity<String> response = restTemplate.exchange(
                url, method, new HttpEntity<>(body, headers), String.class);
        return response.getBody() == null ? "{}" : response.getBody();
    }

    private String collectionUrl() {
        String base = properties.getQdrant().getUrl().trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/collections/" + getCollection();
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

    public record QdrantPoint(long id, List<Double> vector, Map<String, Object> payload) {
    }

    public record QdrantHit(long id, double score) {
    }

    public record QdrantSearchResult(boolean success, List<QdrantHit> hits) {
        public static QdrantSearchResult failure() {
            return new QdrantSearchResult(false, List.of());
        }
    }

    /**
     * Qdrant filter 构造器：逐字段 must + match(value) / match(any)。
     * 同一字段多值走 match.any（OR），不同字段之间是 AND，与 keyword 检索语义一致。
     */
    public static final class QdrantFilter {

        private final List<Map<String, Object>> must = new ArrayList<>();

        public QdrantFilter match(String key, Object value) {
            if (key != null && value != null) {
                must.add(Map.of("key", key, "match", Map.of("value", value)));
            }
            return this;
        }

        public QdrantFilter matchAny(String key, List<?> values) {
            if (key != null && values != null && !values.isEmpty()) {
                must.add(Map.of("key", key, "match", Map.of("any", values)));
            }
            return this;
        }

        public boolean isEmpty() {
            return must.isEmpty();
        }

        Map<String, Object> toMap() {
            return must.isEmpty() ? Map.of() : Map.of("must", must);
        }
    }
}
