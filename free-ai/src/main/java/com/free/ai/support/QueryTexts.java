package com.free.ai.support;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.util.StringUtils;

/**
 * 把「用户消息 + 已确认规划」拼成检索/选规则用的查询文本。
 * <p>
 * <b>为什么需要它</b>：{@code page_generate_from_plan} 场景的用户消息通常只是
 * 「请按已确认的规划生成完整 PageSchema」，真正的需求在 {@code context.plan} 里。
 * 记忆规则的关键词闸门、参考页检索、范例检索、平台资源相关性排序都拿 message 当查询，
 * 只用那句模板话会让所有带关键词的规则（查询事件、首屏默认、分页、弹框…）全部落空。
 * <p>
 * 只取规划里**人写的业务语义**：摘要、section 标题、组件类型/名称、交互描述。
 * 不包含 id、字段路径等噪声。结果有长度上限，避免把整份规划塞进检索请求。
 */
public final class QueryTexts {

    /** 检索/选规则查询文本的长度上限（字符） */
    static final int MAX_CHARS = 600;

    private QueryTexts() {
    }

    /**
     * @param message 原始用户消息；可为空
     * @param plan    已确认的规划（Plan JSON）；为空或不是对象时原样返回 message
     */
    public static String withPlan(String message, JsonNode plan) {
        String base = message == null ? "" : message.trim();
        if (plan == null || !plan.isObject()) {
            return base;
        }
        // 原始消息永不截断：它还要过关键词闸门，截断会漏掉写在后面的约束词。
        // 只有在为检索补充规划语义时才受长度上限约束。
        if (base.length() >= MAX_CHARS) {
            return base;
        }
        StringBuilder sb = new StringBuilder(base);
        append(sb, plan.get("summary"));
        JsonNode sections = plan.get("sections");
        if (sections != null && sections.isArray()) {
            for (JsonNode section : sections) {
                if (sb.length() >= MAX_CHARS) {
                    break;
                }
                append(sb, section.get("title"));
                append(sb, section.get("intent"));
                JsonNode components = section.get("components");
                if (components != null && components.isArray()) {
                    for (JsonNode component : components) {
                        append(sb, component.get("type"));
                        append(sb, component.get("name"));
                    }
                }
                JsonNode interactions = section.get("interactions");
                if (interactions != null && interactions.isArray()) {
                    for (JsonNode interaction : interactions) {
                        append(sb, interaction);
                    }
                }
            }
        }
        return sb.length() > MAX_CHARS ? sb.substring(0, MAX_CHARS) : sb.toString();
    }

    private static void append(StringBuilder sb, JsonNode node) {
        if (node == null || node.isNull() || !node.isValueNode() || sb.length() >= MAX_CHARS) {
            return;
        }
        String text = node.asText("").trim();
        if (!StringUtils.hasText(text)) {
            return;
        }
        if (sb.length() > 0) {
            sb.append(' ');
        }
        sb.append(text);
    }
}
