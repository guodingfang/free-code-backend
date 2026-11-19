package com.free.ai.client.chat;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 上游对话消息。
 * <p>
 * {@code content} 刻意声明为 {@code Object}：OpenAI 兼容协议里它有两种形态 ——
 * <ul>
 *   <li>纯文本：{@code "content": "..."}（String）</li>
 *   <li>多模态：{@code "content": [{"type":"text",...},{"type":"image_url",...}]}（List）</li>
 * </ul>
 * {@code HttpChatProvider.body()} 直接序列化本类，因此不需要为多模态另写 Provider。
 * <p>
 * Java 侧读文本请用 {@link #text()}，不要对 {@code getContent()} 做 String 强转 ——
 * 多模态消息的 content 是 List。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ChatMessage {

    private String role;

    /** String（纯文本）或 List&lt;Map&gt;（多模态 content array） */
    private Object content;

    public static ChatMessage system(String content) {
        return new ChatMessage("system", content);
    }

    public static ChatMessage user(String content) {
        return new ChatMessage("user", content);
    }

    public static ChatMessage assistant(String content) {
        return new ChatMessage("assistant", content);
    }

    /**
     * 多模态 user 消息：文字部分 + 图片部分。
     * <p>
     * {@code text} 保持在前，图片按传入顺序追加 —— 上游按数组顺序理解语义。
     */
    public static ChatMessage userWithImages(String text, List<Map<String, Object>> imageParts) {
        List<Map<String, Object>> parts = new ArrayList<>();
        if (text != null && !text.isBlank()) {
            parts.add(Map.of("type", "text", "text", text));
        }
        if (imageParts != null) {
            parts.addAll(imageParts);
        }
        if (parts.isEmpty()) {
            // 没有文字也没有图：退化成空字符串，避免上游报 content 非法
            return new ChatMessage("user", "");
        }
        return new ChatMessage("user", parts);
    }

    /**
     * 取文本形态的 content。
     * <p>
     * 纯文本消息原样返回；多模态消息只拼 {@code type=text} 的部分（图片是 base64，不能进日志/断言）。
     */
    public String text() {
        if (content == null) {
            return null;
        }
        if (content instanceof String value) {
            return value;
        }
        if (content instanceof List<?> parts) {
            StringBuilder builder = new StringBuilder();
            for (Object part : parts) {
                if (part instanceof Map<?, ?> map
                        && "text".equals(String.valueOf(map.get("type")))
                        && map.get("text") != null) {
                    if (!builder.isEmpty()) {
                        builder.append('\n');
                    }
                    builder.append(map.get("text"));
                }
            }
            return builder.toString();
        }
        return content.toString();
    }

    /** 是否是多模态消息（content 为数组） */
    public boolean hasImages() {
        return content instanceof List;
    }
}
