package com.free.ai.semantic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.free.ai.client.knowledge.MetricsClient;
import com.free.ai.client.page.PageResourceClient;
import com.free.ai.client.page.SemanticPageClient;
import com.free.ai.config.AiProperties;
import com.free.ai.support.AiJson;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * 业务语义注入：把 Plan 引用到的字典项、数据源契约、指标定义带进生成上下文。
 * <p>
 * 设计原则：
 * <ul>
 *   <li><b>按需</b>：只解析 Plan 里出现过的 code，不整库注入；</li>
 *   <li><b>有界</b>：条数与字节双重上限，超限丢弃并给 warning；</li>
 *   <li><b>可降级</b>：任一上游不可达只影响对应片段，不阻塞生成；</li>
 *   <li><b>可裁剪</b>：数据源契约只保留请求参数与响应字段树，砍掉示例 / 脚本等大字段。</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SemanticContextEnricher {

    private final AiProperties properties;
    private final AiJson aiJson;
    private final PageResourceClient resourceClient;
    private final SemanticPageClient pageClient;
    private final MetricsClient metricsClient;

    public EnrichResult enrich(JsonNode plan) {
        AiProperties.Semantics config = properties.getSemantics();
        if (config == null || !config.isEnabled() || plan == null || plan.isNull()) {
            return EnrichResult.empty();
        }
        int maxEach = Math.max(1, config.getMaxDictTypes());
        PlanCodeExtractor.Extracted extracted = PlanCodeExtractor.extract(plan, maxEach);
        if (extracted.dictTypes().isEmpty() && extracted.dataSourceCodes().isEmpty()
                && extracted.metricCodes().isEmpty()) {
            return EnrichResult.empty();
        }

        List<String> warnings = new ArrayList<>();
        ObjectNode payload = aiJson.mapper().createObjectNode();
        injectDicts(extracted, config, payload, warnings);
        injectDataSources(extracted, config, payload, warnings);
        injectMetrics(extracted, config, payload, warnings);
        if (payload.isEmpty()) {
            return new EnrichResult(payload, warnings);
        }
        return new EnrichResult(payload, warnings);
    }

    // ---------------------------------------------------------------- 字典

    private void injectDicts(PlanCodeExtractor.Extracted extracted, AiProperties.Semantics config,
                             ObjectNode payload, List<String> warnings) {
        if (extracted.dictTypes().isEmpty()) {
            return;
        }
        ArrayNode dicts = payload.putArray("dicts");
        int usedBytes = 0;
        int usedTypes = 0;
        boolean truncated = false;
        for (String dictType : extracted.dictTypes()) {
            if (usedTypes >= config.getMaxDictTypes()) {
                truncated = true;
                break;
            }
            List<SemanticPageClient.DictItem> items =
                    pageClient.dictItems(dictType, config.getMaxDictItemsPerType());
            if (items.isEmpty()) {
                warnings.add("字典 " + dictType + " 未取到选项，生成时不要臆造枚举值");
                continue;
            }
            ObjectNode node = aiJson.mapper().createObjectNode();
            node.put("dictType", dictType);
            ArrayNode itemArray = node.putArray("items");
            for (SemanticPageClient.DictItem item : items) {
                ObjectNode entry = itemArray.addObject();
                if (StringUtils.hasText(item.label())) {
                    entry.put("label", item.label());
                }
                if (StringUtils.hasText(item.value())) {
                    entry.put("value", item.value());
                }
            }
            int bytes = aiJson.writeBytes(node).length;
            if (usedBytes + bytes > config.getMaxDictBytes()) {
                truncated = true;
                break;
            }
            dicts.add(node);
            usedBytes += bytes;
            usedTypes++;
        }
        if (truncated) {
            warnings.add("字典项超过注入上限（" + config.getMaxDictTypes() + " 个 / "
                    + config.getMaxDictBytes() + " 字节），部分字典未注入");
        }
        if (dicts.isEmpty()) {
            payload.remove("dicts");
        }
    }

    // ---------------------------------------------------------------- 数据源

    private void injectDataSources(PlanCodeExtractor.Extracted extracted, AiProperties.Semantics config,
                                   ObjectNode payload, List<String> warnings) {
        if (extracted.dataSourceCodes().isEmpty()) {
            return;
        }
        PageResourceClient.ResourceSnapshot snapshot = resourceClient.snapshot();
        ArrayNode array = payload.putArray("dataSources");
        int usedBytes = 0;
        int used = 0;
        boolean truncated = false;
        for (String code : extracted.dataSourceCodes()) {
            if (used >= config.getMaxDataSources()) {
                truncated = true;
                break;
            }
            Long id = snapshot.dataSourceIdByCode().get(code);
            if (id == null) {
                warnings.add("数据源 " + code + " 未在 free-page 清单中找到，生成时不要引用");
                continue;
            }
            JsonNode contract = pageClient.dataSourceContract(id);
            if (contract == null) {
                warnings.add("数据源 " + code + " 契约不可用，字段名未经确认");
                continue;
            }
            JsonNode trimmed = trimContract(contract, config);
            ObjectNode node = aiJson.mapper().createObjectNode();
            node.put("code", code);
            node.set("contract", trimmed);
            int bytes = aiJson.writeBytes(node).length;
            if (bytes > config.getMaxContractBytes()
                    || usedBytes + bytes > config.getMaxContractTotalBytes()) {
                truncated = true;
                continue;
            }
            array.add(node);
            usedBytes += bytes;
            used++;
        }
        if (truncated) {
            warnings.add("数据源契约超过注入上限（" + config.getMaxDataSources() + " 个 / "
                    + config.getMaxContractTotalBytes() + " 字节），部分契约未注入");
        }
        if (array.isEmpty()) {
            payload.remove("dataSources");
        }
    }

    /** 只保留 request（method / url / params）与 responseData 的字段树 */
    private JsonNode trimContract(JsonNode contract, AiProperties.Semantics config) {
        ObjectNode out = aiJson.mapper().createObjectNode();
        JsonNode request = contract.get("request");
        if (request != null && request.isObject()) {
            ObjectNode req = out.putObject("request");
            copyScalar(request, req, "method");
            copyScalar(request, req, "url");
            copyScalar(request, req, "path");
            JsonNode params = request.get("params");
            if (params != null) {
                int[] remaining = {Math.max(1, config.getMaxContractFields())};
                JsonNode trimmed = trimValue(params, 1, config, remaining);
                if (trimmed != null) {
                    req.set("params", trimmed);
                }
            }
        }
        JsonNode response = contract.get("responseData");
        if (response == null) {
            response = contract.get("response");
        }
        if (response != null) {
            int[] remaining = {Math.max(1, config.getMaxContractFields())};
            JsonNode trimmed = trimValue(response, 1, config, remaining);
            if (trimmed != null) {
                out.set("responseData", trimmed);
            }
        }
        if (out.isEmpty()) {
            int[] remaining = {Math.max(1, config.getMaxContractFields())};
            JsonNode trimmed = trimValue(contract, 1, config, remaining);
            return trimmed == null ? aiJson.mapper().createObjectNode() : trimmed;
        }
        return out;
    }

    private JsonNode trimValue(JsonNode node, int depth, AiProperties.Semantics config,
                               int[] remaining) {
        if (node == null || remaining[0] <= 0) {
            return null;
        }
        if (node.isObject()) {
            ObjectNode obj = aiJson.mapper().createObjectNode();
            var fields = node.fields();
            while (fields.hasNext() && remaining[0] > 0) {
                var entry = fields.next();
                JsonNode value = entry.getValue();
                if (depth >= config.getMaxContractDepth() && !value.isValueNode()) {
                    continue;
                }
                JsonNode child = trimValue(value, depth + 1, config, remaining);
                if (child != null) {
                    obj.set(entry.getKey(), child);
                    remaining[0]--;
                }
            }
            return obj;
        }
        if (node.isArray()) {
            ArrayNode array = aiJson.mapper().createArrayNode();
            if (!node.isEmpty() && depth < config.getMaxContractDepth()) {
                JsonNode child = trimValue(node.get(0), depth + 1, config, remaining);
                if (child != null) {
                    array.add(child);
                }
            }
            return array;
        }
        remaining[0]--;
        return node;
    }

    private void copyScalar(JsonNode from, ObjectNode to, String field) {
        JsonNode value = from.get(field);
        if (value != null && value.isValueNode()) {
            to.set(field, value);
        }
    }

    // ---------------------------------------------------------------- 指标

    private void injectMetrics(PlanCodeExtractor.Extracted extracted, AiProperties.Semantics config,
                               ObjectNode payload, List<String> warnings) {
        if (extracted.metricCodes().isEmpty()) {
            return;
        }
        MetricsClient.ResolveResult resolved = metricsClient.resolve(
                new ArrayList<>(extracted.metricCodes()), null, null, config.getMaxMetrics());
        if (!resolved.available()) {
            warnings.add("指标定义不可用（" + resolved.message() + "），本次不注入指标口径");
            return;
        }
        if (resolved.isEmpty()) {
            warnings.add("Plan 引用的指标在知识库中不存在：" + extracted.metricCodes());
            return;
        }
        ArrayNode array = payload.putArray("metrics");
        int usedBytes = 0;
        boolean truncated = false;
        for (MetricsClient.MetricDef metric : resolved.metrics()) {
            ObjectNode node = aiJson.mapper().createObjectNode();
            node.put("code", metric.code());
            putIfPresent(node, "name", metric.name());
            putIfPresent(node, "unit", metric.unit());
            putIfPresent(node, "definition", metric.definition());
            putIfPresent(node, "calcMode", metric.calcMode());
            putIfPresent(node, "granularity", metric.granularity());
            if (metric.dimensions() != null && !metric.dimensions().isEmpty()) {
                ArrayNode dimensions = node.putArray("dimensions");
                metric.dimensions().forEach(dimensions::add);
            }
            if (metric.dataSourceCodes() != null && !metric.dataSourceCodes().isEmpty()) {
                ArrayNode codes = node.putArray("dataSourceCodes");
                metric.dataSourceCodes().forEach(codes::add);
            }
            int bytes = aiJson.writeBytes(node).length;
            if (usedBytes + bytes > config.getMaxMetricBytes()) {
                truncated = true;
                break;
            }
            array.add(node);
            usedBytes += bytes;
        }
        if (truncated) {
            warnings.add("指标超过注入上限（" + config.getMaxMetricBytes() + " 字节），部分指标未注入");
        }
        if (array.isEmpty()) {
            payload.remove("metrics");
        }
    }

    private void putIfPresent(ObjectNode node, String field, String value) {
        if (StringUtils.hasText(value)) {
            node.put(field, value);
        }
    }

    public record EnrichResult(ObjectNode payload, List<String> warnings) {
        static EnrichResult empty() {
            return new EnrichResult(null, List.of());
        }
    }
}
