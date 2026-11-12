package com.free.ai.service.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.free.ai.client.knowledge.KnowledgeClient;
import com.free.ai.client.knowledge.MetricsClient;
import com.free.ai.client.page.PageResourceClient;
import com.free.ai.config.AiProperties;
import com.free.ai.model.dto.PagePlanContextDTO;
import com.free.ai.support.AiJson;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * Plan 阶段的上下文载荷：知识引用、平台资源、指标口径。
 * <p>
 * 从 {@code PagePlanServiceImpl} 抽出；只负责把外部只读资源转成 prompt 需要的 JSON，
 * 不涉及 Plan 落库与状态机。
 */
@Component
@RequiredArgsConstructor
public class PagePlanResourceBuilder {

    private static final int MAX_RESOURCE_KEYS = 200;

    private final AiJson aiJson;
    private final AiProperties properties;
    private final MetricsClient metricsClient;
    private final PageResourceClient pageResourceClient;

    public JsonNode filters(PagePlanContextDTO context) {
        ObjectNode filters = aiJson.mapper().createObjectNode();
        JsonNode custom = context.getKnowledgeFilters();
        if (custom != null && custom.isObject()) {
            filters.setAll((ObjectNode) custom.deepCopy());
        }
        if (StringUtils.hasText(context.getPageId())) {
            filters.put("pageId", context.getPageId());
        }
        if (StringUtils.hasText(context.getModuleId())) {
            filters.put("moduleId", context.getModuleId());
        }
        return filters;
    }

    public JsonNode knowledge(KnowledgeClient.RetrieveResult retrieved) {
        ObjectNode knowledge = aiJson.mapper().createObjectNode();
        knowledge.put("mode", retrieved.mode());
        knowledge.put("vectorUsed", retrieved.vectorUsed());
        knowledge.put("fallback", retrieved.fallback());
        ArrayNode chunks = knowledge.putArray("chunks");
        if (retrieved.chunks() != null) {
            for (KnowledgeClient.RetrievedChunk chunk : retrieved.chunks()) {
                ObjectNode node = chunks.addObject();
                node.put("chunkId", chunk.chunkId());
                putIfPresent(node, "documentId", chunk.documentId());
                putIfPresent(node, "documentTitle", chunk.documentTitle());
                putIfPresent(node, "headingPath", chunk.headingPath());
                putIfPresent(node, "chunkType", chunk.chunkType());
                node.put("text", chunk.text());
            }
        }
        return knowledge;
    }

    public JsonNode resources(String query, String moduleIdText, List<String> warnings) {
        ObjectNode resources = aiJson.mapper().createObjectNode();
        PageResourceClient.ResourceSnapshot snapshot = pageResourceClient.snapshot();
        if (snapshot.dataSourceAvailable()) {
            putLimited(resources, "dataSourceCodes", snapshot.dataSources());
        }
        if (snapshot.dictAvailable()) {
            putLimited(resources, "dictTypes", snapshot.dictTypes());
        }
        if (snapshot.variableAvailable()) {
            putLimited(resources, "variableCodes", snapshot.variableCodes());
        }
        if (snapshot.moduleAvailable()) {
            putLimited(resources, "moduleIds", snapshot.moduleKeys());
        }
        putMetrics(resources, query, moduleIdText, warnings);
        return resources;
    }

    /**
     * 指标定义只注入「与本次需求相关」的少量条目（默认 10 条），用于约束口径 / 单位 / 字段命名。
     * 知识域不可用时只降级为 warning。
     */
    private void putMetrics(ObjectNode resources, String query, String moduleIdText,
                            List<String> warnings) {
        AiProperties.Semantics semantics = properties.getSemantics();
        if (semantics == null || !semantics.isEnabled() || !StringUtils.hasText(query)) {
            return;
        }
        MetricsClient.ResolveResult resolved = metricsClient.resolve(
                null, query, parseLongOrNull(moduleIdText), semantics.getMaxMetrics());
        if (!resolved.available()) {
            warnings.add("指标定义不可用（" + resolved.message() + "），本次规划不含指标口径");
            return;
        }
        if (resolved.isEmpty()) {
            return;
        }
        ArrayNode metrics = resources.putArray("metrics");
        int usedBytes = 0;
        for (MetricsClient.MetricDef metric : resolved.metrics()) {
            ObjectNode node = metrics.addObject();
            node.put("code", metric.code());
            putIfPresent(node, "name", metric.name());
            putIfPresent(node, "unit", metric.unit());
            putIfPresent(node, "definition", metric.definition());
            putIfPresent(node, "calcMode", metric.calcMode());
            putIfPresent(node, "granularity", metric.granularity());
            if (metric.dataSourceCodes() != null && !metric.dataSourceCodes().isEmpty()) {
                ArrayNode codes = node.putArray("dataSourceCodes");
                metric.dataSourceCodes().forEach(codes::add);
            }
            usedBytes += aiJson.writeBytes(node).length;
            if (usedBytes > semantics.getMaxMetricBytes()) {
                warnings.add("指标超过注入上限（" + semantics.getMaxMetricBytes() + " 字节），部分指标未注入");
                break;
            }
        }
    }

    private void putLimited(ObjectNode target, String field, Set<String> values) {
        if (values == null || values.isEmpty()) {
            return;
        }
        List<String> sorted = values.stream()
                .filter(StringUtils::hasText)
                .sorted(Comparator.naturalOrder())
                .limit(MAX_RESOURCE_KEYS)
                .toList();
        ArrayNode array = target.putArray(field);
        sorted.forEach(array::add);
    }

    private void putIfPresent(ObjectNode node, String field, String value) {
        if (StringUtils.hasText(value)) {
            node.put(field, value);
        }
    }

    private Long parseLongOrNull(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
