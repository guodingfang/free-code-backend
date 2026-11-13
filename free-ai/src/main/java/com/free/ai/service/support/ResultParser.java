package com.free.ai.service.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.support.AiJson;
import com.free.ai.support.HashUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * 解析模型输出。失败不抛异常：返回 type=raw，前端可以展示原文或提示重试。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ResultParser {

    private final AiJson aiJson;

    /**
     * 页面场景：要求输出 PageSchema（或带 schema 的信封）。
     */
    public ParsedResult parse(String content, int maxSchemaBytes) {
        content = stripBom(content);
        if (!StringUtils.hasText(content)) {
            return ParsedResult.raw("", "模型没有返回内容");
        }

        JsonNode root = unwrapTextual(parseContent(content));
        if (root == null) {
            return ParsedResult.raw(content, "模型未返回可解析的 JSON");
        }
        if (!root.isObject()) {
            return ParsedResult.raw(content, "模型返回的不是 JSON 对象");
        }

        List<String> warnings = new ArrayList<>();
        JsonNode schema = null;
        String explanation = "";
        if (!stripBom(content).trim().endsWith("}") && !stripBom(content).trim().endsWith("]")) {
            warnings.add("模型输出可能被截断，已尝试自动补齐闭合括号");
        }

        if (root.has("schema")) {
            schema = resolveSchema(root.get("schema"), warnings);
            explanation = text(root, "explanation");
            readWarnings(root, warnings);
            String declaredType = text(root, "type");
            if (StringUtils.hasText(declaredType) && !"full".equals(declaredType)) {
                warnings.add("模型返回 type=" + declaredType + "，v1 只支持完整 schema，请谨慎应用");
            }
        } else if (root.has("elements") || root.has("elementsMap")) {
            schema = root;
            warnings.add("模型直接返回 PageSchema，已自动包装");
        }

        if (schema == null) {
            return ParsedResult.raw(content, "模型返回的 JSON 中没有 PageSchema");
        }
        if (!schema.isObject()) {
            return ParsedResult.raw(content, "模型返回的 PageSchema 不是 JSON 对象");
        }
        return full(content, schema, explanation, warnings, maxSchemaBytes);
    }

    /**
     * 非页面场景：接受任意 JSON 对象（Mock 场景还允许数组）。
     * 兼容模型仍然套一层 {type, schema, explanation} 信封的写法。
     */
    public ParsedResult parseStructured(String content, int maxSchemaBytes) {
        content = stripBom(content);
        if (!StringUtils.hasText(content)) {
            return ParsedResult.raw("", "模型没有返回内容");
        }

        JsonNode root = unwrapTextual(parseContent(content));
        if (root == null) {
            return ParsedResult.raw(content, "模型未返回可解析的 JSON");
        }
        if (!root.isObject() && !root.isArray()) {
            return ParsedResult.raw(content, "模型返回的不是 JSON 对象或数组");
        }

        List<String> warnings = new ArrayList<>();
        JsonNode schema = root;
        String explanation = "";

        if (root.isObject()) {
            explanation = text(root, "explanation");
            readWarnings(root, warnings);
            if (isEnvelope(root)) {
                JsonNode resolved = resolveSchema(root.get("schema"), warnings);
                if (resolved != null) {
                    schema = resolved;
                }
            }
        }
        return full(content, schema, explanation, warnings, maxSchemaBytes);
    }

    private ParsedResult full(String content, JsonNode schema, String explanation,
                              List<String> warnings, int maxSchemaBytes) {
        byte[] schemaBytes = aiJson.writeBytes(schema);
        if (schemaBytes.length > maxSchemaBytes) {
            warnings.add("生成结果超过 " + maxSchemaBytes + " 字节上限，应用前请确认完整性");
        }
        String schemaHash = HashUtils.sha256Hex(schemaBytes).substring(0, 16);

        return ParsedResult.builder()
                .type("full")
                .schema(schema)
                .explanation(explanation)
                .warnings(warnings)
                .parseOk(true)
                .schemaBytes(schemaBytes.length)
                .schemaHash(schemaHash)
                .rawContent(content)
                .build();
    }

    private JsonNode resolveSchema(JsonNode schemaNode, List<String> warnings) {
        if (schemaNode == null || schemaNode.isNull()) {
            return null;
        }
        if (schemaNode.isObject() || schemaNode.isArray()) {
            return schemaNode;
        }
        if (schemaNode.isTextual()) {
            JsonNode inner = parseContent(schemaNode.asText());
            if (inner != null && (inner.isObject() || inner.isArray())) {
                warnings.add("schema 是二次编码的 JSON，已自动解析");
                return inner;
            }
        }
        return null;
    }

    /**
     * 只在明显的 {type:"full"|"raw", schema:...} 信封上解包，
     * 避免把 Mock 数据里恰好叫 schema 的业务字段误当成信封。
     */
    private boolean isEnvelope(JsonNode root) {
        if (!root.has("schema")) {
            return false;
        }
        String declaredType = text(root, "type");
        if ("full".equals(declaredType) || "raw".equals(declaredType)) {
            return true;
        }
        return root.size() <= 4
                && (root.has("explanation") || root.has("warnings"))
                && !root.has("api") && !root.has("columns") && !root.has("grids")
                && !root.has("items") && !root.has("actions") && !root.has("variables")
                && !root.has("dicts") && !root.has("findings") && !root.has("tokens");
    }

    private JsonNode unwrapTextual(JsonNode root) {
        if (root != null && root.isTextual()) {
            JsonNode inner = parseContent(root.asText());
            if (inner != null) {
                return inner;
            }
        }
        return root;
    }

    /**
     * 先按原文解析；失败则取第一个 { 到最后一个 }（或 [ 到 ]）之间的内容，
     * 兼容 Markdown 代码围栏和前后说明文字。
     */
    private String stripBom(String content) {
        if (content == null || content.isEmpty()) {
            return content;
        }
        int index = 0;
        while (index < content.length()) {
            char ch = content.charAt(index);
            if (ch == '\uFEFF' || ch == '\u200B') {
                index++;
            } else {
                break;
            }
        }
        return index == 0 ? content : content.substring(index);
    }

    private JsonNode parseContent(String content) {
        String trimmed = stripBom(content).trim();
        JsonNode direct = aiJson.tryRead(trimmed);
        if (direct != null) {
            return direct;
        }
        JsonNode salvaged = salvage(trimmed);
        if (salvaged != null) {
            return salvaged;
        }
        JsonNode object = readBetween(trimmed, '{', '}');
        JsonNode array = readBetween(trimmed, '[', ']');
        if (object != null && array != null) {
            return trimmed.indexOf('{') <= trimmed.indexOf('[') ? object : array;
        }
        return object != null ? object : array;
    }

    /**
     * 模型偶尔会少输出最后 1–2 个闭合括号（finish_reason 仍是 stop）。
     * 在字符串之外按栈补齐 {} / []，只补齐、不猜内容。
     */
    private JsonNode salvage(String content) {
        int start = -1;
        for (int i = 0; i < content.length(); i++) {
            char ch = content.charAt(i);
            if (ch == '{' || ch == '[') {
                start = i;
                break;
            }
        }
        if (start < 0) {
            return null;
        }
        java.util.Deque<Character> stack = new java.util.ArrayDeque<>();
        boolean inString = false;
        boolean escaped = false;
        for (int i = start; i < content.length(); i++) {
            char ch = content.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (ch == '\\') {
                    escaped = true;
                } else if (ch == '"') {
                    inString = false;
                }
                continue;
            }
            if (ch == '"') {
                inString = true;
            } else if (ch == '{') {
                stack.push('}');
            } else if (ch == '[') {
                stack.push(']');
            } else if (ch == '}' || ch == ']') {
                if (stack.isEmpty() || stack.peek() != ch) {
                    return null;
                }
                stack.pop();
            }
        }
        if (inString || stack.isEmpty()) {
            return null;
        }
        StringBuilder repaired = new StringBuilder(content.substring(start));
        while (!stack.isEmpty()) {
            int last = repaired.length() - 1;
            while (last >= 0 && Character.isWhitespace(repaired.charAt(last))) {
                last--;
            }
            if (last >= 0 && repaired.charAt(last) == ',') {
                repaired.deleteCharAt(last);
            }
            repaired.append(stack.pop());
        }
        return aiJson.tryRead(repaired.toString());
    }

    private JsonNode readBetween(String content, char open, char close) {
        int start = content.indexOf(open);
        int end = content.lastIndexOf(close);
        if (start < 0 || end <= start) {
            return null;
        }
        return aiJson.tryRead(content.substring(start, end + 1));
    }

    private void readWarnings(JsonNode root, List<String> warnings) {
        JsonNode node = root.get("warnings");
        if (node == null || !node.isArray()) {
            return;
        }
        node.forEach(item -> {
            if (item.isTextual() && StringUtils.hasText(item.asText())) {
                warnings.add(item.asText());
            }
        });
    }

    private String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isTextual() ? value.asText() : "";
    }
}
