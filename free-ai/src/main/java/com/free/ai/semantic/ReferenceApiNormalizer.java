package com.free.ai.semantic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 把模型内联的接口归一为平台数据源引用，并从参考页补齐筛选器 transforms。
 * <p>
 * 从 {@link BindingNormalizer} 抽出，避免“参考资源归一”和“数据绑定补齐”混在一个大类里。
 */
@Component
public class ReferenceApiNormalizer {

    public void normalize(JsonNode schema, JsonNode referencePages, List<String> warnings) {
        JsonNode apis = schema.get("apis");
        if (apis == null || !apis.isObject()) {
            return;
        }
        Map<String, JsonNode> refByUrl = new LinkedHashMap<>();
        Map<String, JsonNode> refFilters = new LinkedHashMap<>();
        collectReferences(referencePages, refByUrl, refFilters);
        normalizeApis(schema, apis, refByUrl, warnings);
        normalizeFilterTransforms(schema, refFilters, warnings);
    }

    private void collectReferences(JsonNode referencePages,
                                   Map<String, JsonNode> refByUrl,
                                   Map<String, JsonNode> refFilters) {
        for (JsonNode page : referencePages) {
            JsonNode refApis = page.get("apis");
            if (refApis != null && refApis.isArray()) {
                for (JsonNode api : refApis) {
                    String code = text(api, "dataSourceCode");
                    String url = text(api, "url");
                    if (StringUtils.hasText(code) && StringUtils.hasText(url)) {
                        refByUrl.putIfAbsent(normalizeUrl(url), api);
                    }
                }
            }
            JsonNode elements = page.get("elements");
            if (elements == null || !elements.isArray()) {
                continue;
            }
            for (JsonNode element : elements) {
                String type = text(element, "type");
                if (!isFilterType(type)) {
                    continue;
                }
                String name = text(element.path("props").path("formItem"), "name");
                if (StringUtils.hasText(name) && element.get("api") instanceof ObjectNode) {
                    refFilters.putIfAbsent(type + "|" + name, element);
                }
            }
        }
    }

    private void normalizeApis(JsonNode schema, JsonNode apis,
                               Map<String, JsonNode> refByUrl, List<String> warnings) {
        int normalized = 0;
        var fields = apis.fields();
        while (fields.hasNext()) {
            var entry = fields.next();
            if (!(entry.getValue() instanceof ObjectNode api)) {
                continue;
            }
            if ("dataSource".equals(text(api, "sourceType"))) {
                api.put("sourceType", "api");
            }
            String url = text(api, "url");
            JsonNode ref = StringUtils.hasText(url) ? refByUrl.get(normalizeUrl(url)) : null;
            String code = ref == null ? "" : text(ref, "dataSourceCode");
            if (!StringUtils.hasText(code)) {
                continue;
            }
            api.put("sourceType", "api");
            api.put("dataSourceCode", code);
            ObjectNode source = object(api, "source");
            source.put("mode", "reference");
            String moduleId = text(schema, "moduleId");
            if (StringUtils.hasText(moduleId)) {
                source.put("moduleId", moduleId);
            }
            normalized++;
        }
        if (normalized > 0) {
            warnings.add("已把 " + normalized + " 个内联接口归一为平台数据源引用");
        }
    }

    private void normalizeFilterTransforms(JsonNode schema, Map<String, JsonNode> refFilters,
                                           List<String> warnings) {
        JsonNode elementsMap = schema.get("elementsMap");
        if (elementsMap == null || !elementsMap.isObject()) {
            return;
        }
        int transformed = 0;
        var elements = elementsMap.fields();
        while (elements.hasNext()) {
            var entry = elements.next();
            if (!(entry.getValue() instanceof ObjectNode element)) {
                continue;
            }
            String type = text(element, "type");
            if (!isFilterType(type)) {
                continue;
            }
            ObjectNode config = object(element, "config");
            JsonNode apiConfig = config.get("api");
            if (!(apiConfig instanceof ObjectNode) || !StringUtils.hasText(text(apiConfig, "apiId"))) {
                continue;
            }
            String name = text(config.path("props").path("formItem"), "name");
            JsonNode ref = refFilters.get(type + "|" + name);
            if (ref == null || !(ref.get("api") instanceof ObjectNode refApi)) {
                continue;
            }
            ObjectNode target = object(config, "api");
            JsonNode transforms = refApi.get("transforms");
            if (transforms != null && !transforms.isNull()
                    && (!target.hasNonNull("transforms") || target.get("transforms").isEmpty())) {
                target.set("transforms", transforms.deepCopy());
                transformed++;
            }
            copyIfMissing(target, refApi, "sourceField");
            copyIfMissing(target, refApi, "dictType");
        }
        if (transformed > 0) {
            warnings.add("已从参考页面补齐 " + transformed + " 个筛选器的 transforms");
        }
    }

    private boolean isFilterType(String type) {
        return "Select".equals(type) || "Cascader".equals(type) || "DatePickerRange".equals(type);
    }

    private String normalizeUrl(String url) {
        if (url == null) {
            return "";
        }
        int query = url.indexOf('?');
        return query < 0 ? url.trim() : url.substring(0, query).trim();
    }

    private void copyIfMissing(ObjectNode target, ObjectNode source, String key) {
        if (target.hasNonNull(key) && !target.get(key).asText("").isBlank()) {
            return;
        }
        JsonNode value = source.get(key);
        if (value != null && !value.isNull()) {
            target.set(key, value.deepCopy());
        }
    }

    private ObjectNode object(ObjectNode parent, String key) {
        JsonNode value = parent.get(key);
        if (value instanceof ObjectNode object) {
            return object;
        }
        return parent.putObject(key);
    }

    private String text(JsonNode node, String key) {
        JsonNode value = node.get(key);
        return value == null || value.isNull() ? "" : value.asText("");
    }
}
