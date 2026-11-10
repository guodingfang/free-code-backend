package com.free.ai.semantic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.List;

/**
 * 给生成页补平台默认布局/样式。
 * <p>
 * 只补缺失值，不覆盖模型或用户已经写好的样式；值取自营收总览现有页面的视觉规范，
 * 使用平台主题变量，换主题时仍然成立。
 */
@Component
public class PageStyleNormalizer {

    public void apply(JsonNode schema) {
        if (schema == null || !schema.isObject()) {
            return;
        }
        ObjectNode page = (ObjectNode) schema;
        ObjectNode pageConfig = object(page, "config");
        ObjectNode pageStyle = object(pageConfig, "style");
        putIfMissing(pageStyle, "backgroundColor", "var(--background-color-emphasis)");
        putIfMissing(pageStyle, "padding", "16px");

        JsonNode elementsMap = page.get("elementsMap");
        if (elementsMap == null || !elementsMap.isObject()) {
            return;
        }
        var fields = elementsMap.fields();
        while (fields.hasNext()) {
            var entry = fields.next();
            if (!(entry.getValue() instanceof ObjectNode element)) {
                continue;
            }
            String type = text(element, "type");
            ObjectNode config = object(element, "config");
            ObjectNode props = object(config, "props");
            ObjectNode style = object(config, "style");
            switch (type == null ? "" : type) {
                case "PageContainer" -> {
                    putIfMissing(props, "title", firstNonBlank(text(page, "pageName"), "页面"));
                    putIfMissing(props, "showHeader", false);
                    putIfMissing(props, "autoContentHeight", true);
                    putIfMissing(props, "showSlotHeader", true);
                    putIfMissing(style, "height", "100%");
                    putIfMissing(style, "backgroundColor", "var(--background-color-emphasis)");
                    putIfMissing(style, "margin", "0px");
                    putIfMissing(style, "padding", "0px");
                }
                case "SearchForm" -> {
                    putIfMissing(props, "searchText", "查询");
                    putIfMissing(props, "resetText", "重置");
                    putIfMissing(props, "inline", true);
                    putIfMissing(props, "labelPosition", "right");
                    putIfMissing(style, "padding", "20px");
                    putIfMissing(style, "backgroundColor", "var(--background-color)");
                    putIfMissing(style, "borderRadius", "4px");
                    putIfMissing(style, "margin", "0px 0px 16px 0px");
                }
                case "Grid" -> {
                    putIfMissing(props, "rows", "auto");
                    putIfMissing(props, "justifyItems", "stretch");
                    putIfMissing(props, "alignItems", "stretch");
                    putIfMissing(props, "justifyContent", "start");
                    putIfMissing(props, "alignContent", "start");
                    putIfMissing(style, "padding", "0px");
                    putIfMissing(style, "margin", "0px 0px 16px 0px");
                }
                case "CardPro" -> {
                    putIfMissing(props, "showHeader", true);
                    putIfMissing(props, "showHeaderSplitLine", true);
                    putIfMissing(props, "allowCollapse", true);
                    putIfMissing(props, "maxContentHeight", "1000px");
                    putIfMissing(props, "showSlotHeader", false);
                    putIfMissing(props, "showSlotFooter", false);
                    putIfMissing(style, "padding", "10px 20px 20px 20px");
                    putIfMissing(style, "borderRadius", "10px");
                    putIfMissing(style, "borderWidth", "1px");
                    putIfMissing(style, "borderStyle", "solid");
                    putIfMissing(style, "borderColor", "var(--el-border-color-light)");
                    putIfMissing(style, "backgroundColor", "var(--background-color)");
                    putIfMissing(style, "margin", "0px 0px 16px 0px");
                }
                case "DataCard" -> {
                    putIfMissing(props, "emptyText", "暂无数据");
                    putIfMissing(props, "showIcon", true);
                    putIfMissing(props, "labelField", "label");
                    putIfMissing(props, "valueField", "value");
                    putIfMissing(style, "border", "1px solid var(--el-border-color)");
                    putIfMissing(style, "borderRadius", "8px");
                    putIfMissing(style, "padding", "20px");
                    putIfMissing(style, "margin", "0px");
                    putIfMissing(style, "backgroundColor", "var(--background-color)");
                }
                case "TablePro" -> {
                    putIfMissing(props, "border", true);
                    putIfMissing(props, "stripe", true);
                    putIfMissing(props, "showHeader", true);
                    putIfMissing(props, "size", "medium");
                    putIfMissing(props, "emptyText", "暂无数据");
                    putIfMissing(style, "borderRadius", "8px");
                }
                default -> {
                }
            }
        }
    }

    private void putIfMissing(ObjectNode target, String key, String value) {
        JsonNode existing = target.get(key);
        if (existing == null || existing.isNull()
                || (existing.isValueNode() && !StringUtils.hasText(existing.asText()))) {
            target.put(key, value);
        }
    }

    private void putIfMissing(ObjectNode target, String key, boolean value) {
        if (!target.has(key) || target.get(key).isNull()) {
            target.put(key, value);
        }
    }

    private ObjectNode object(ObjectNode parent, String key) {
        JsonNode value = parent.get(key);
        if (value instanceof ObjectNode node) {
            return node;
        }
        return parent.putObject(key);
    }

    private String text(JsonNode node, String field) {
        if (node == null || !node.isObject()) {
            return null;
        }
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isValueNode()) {
            return null;
        }
        String text = value.asText();
        return StringUtils.hasText(text) ? text.trim() : null;
    }

    private String firstNonBlank(String... values) {
        for (String value : values) {
            if (StringUtils.hasText(value)) {
                return value;
            }
        }
        return null;
    }
}
