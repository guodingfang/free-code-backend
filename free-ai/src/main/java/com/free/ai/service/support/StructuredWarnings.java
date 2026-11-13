package com.free.ai.service.support;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.List;

/**
 * 把生成过程中的中文 warning 映射为前端可消费的结构化告警。
 * <p>
 * 原 {@code validation.warnings} / {@code result.warnings} 保持字符串不变，
 * 新增 {@code result.structuredWarnings}，前端可按 code/target/action 做定位或跳转。
 */
public final class StructuredWarnings {

    private StructuredWarnings() {
    }

    public static ArrayNode build(JsonNodeFactory factory, List<String> warnings) {
        ArrayNode array = factory.arrayNode();
        if (warnings == null) {
            return array;
        }
        for (String message : warnings) {
            if (message == null || message.isBlank()) {
                continue;
            }
            Warning warning = classify(message);
            ObjectNode item = array.addObject();
            item.put("code", warning.code());
            item.put("severity", warning.severity());
            item.put("target", warning.target());
            item.put("action", warning.action());
            item.put("message", message);
        }
        return array;
    }

    private static Warning classify(String message) {
        if (message.contains("截断") || message.contains("长度上限") || message.contains("字节上限")) {
            return new Warning("OUTPUT_TRUNCATED", "error", "output", "retry_or_narrow");
        }
        if (message.contains("自动修复为完整 JSON")) {
            return new Warning("JSON_REPAIRED", "warning", "schema", "review");
        }
        if (message.contains("自动补中间层 Tab")) {
            return new Warning("TAB_INSERTED", "info", "elements", "none");
        }
        if (message.contains("不允许放在") || message.contains("找不到合法父级")) {
            return new Warning("CHILD_TYPE_REPAIRED", "warning", "elements", "review");
        }
        if (message.contains("未定义字典")) {
            return new Warning("DICT_REF_REMOVED", "warning", "dicts", "review");
        }
        if (message.contains("内联接口归一")) {
            return new Warning("API_REFERENCE_NORMALIZED", "info", "apis", "none");
        }
        if (message.contains("样式默认值")) {
            return new Warning("CONTRACT_STYLE_DEFAULTED", "info", "style", "none");
        }
        if (message.contains("已从参考页面补齐数据映射")) {
            return new Warning("BINDING_AUTO_FILLED", "warning", "elements", "review");
        }
        if (message.contains("dicts/variables/events")) {
            return new Warning("COLLECTION_NORMALIZED", "info", "schema", "none");
        }
        if (message.contains("elementsMap 清理")) {
            return new Warning("MAP_CLEANED", "warning", "elementsMap", "review");
        }
        if (message.contains("补进 elementsMap")) {
            return new Warning("TREE_MAP_SYNCED", "info", "elementsMap", "none");
        }
        if (message.contains("不可达") || message.contains("RESOURCE_UNREACHABLE")) {
            return new Warning("RESOURCE_UNREACHABLE", "warning", "resources", "retry_later");
        }
        return new Warning("VALIDATION_WARNING", "warning", "schema", "review");
    }

    private record Warning(String code, String severity, String target, String action) {
    }
}
