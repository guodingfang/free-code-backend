package com.free.ai.prompt;

import com.free.ai.client.chat.ChatMessage;
import com.free.ai.model.document.AiMessageDoc;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;

/**
 * 历史窗口：页面场景只带历史用户指令 + assistant 的 explanation，
 * 不带历史完整 schema（当前 schema 已在 context 中），避免上下文爆炸。
 */
@Component
public class HistoryBuilder {

    private static final int MAX_ONE_MESSAGE_CHARS = 4000;

    public List<ChatMessage> build(List<AiMessageDoc> history, int maxMessages, int maxChars) {
        if (history == null || history.isEmpty() || maxMessages <= 0 || maxChars <= 0) {
            return new ArrayList<>();
        }
        int from = Math.max(0, history.size() - maxMessages);
        List<AiMessageDoc> window = history.subList(from, history.size());

        LinkedList<ChatMessage> result = new LinkedList<>();
        int used = 0;
        for (int i = window.size() - 1; i >= 0; i--) {
            AiMessageDoc message = window.get(i);
            if (message.getStatus() != null && !"final".equals(message.getStatus())) {
                continue;
            }
            String role = message.getRole();
            if (!"user".equals(role) && !"assistant".equals(role)) {
                continue;
            }
            String text = historyText(message);
            if (!StringUtils.hasText(text)) {
                continue;
            }
            if (text.length() > MAX_ONE_MESSAGE_CHARS) {
                text = text.substring(0, MAX_ONE_MESSAGE_CHARS) + "…";
            }
            int remaining = maxChars - used;
            if (remaining <= 0) {
                break;
            }
            if (text.length() > remaining) {
                text = text.substring(0, remaining) + "…";
            }
            result.addFirst(new ChatMessage(role, text));
            used += text.length();
        }
        return result;
    }

    private String historyText(AiMessageDoc message) {
        if ("user".equals(message.getRole())) {
            return message.getContent();
        }
        if (StringUtils.hasText(message.getExplanation())) {
            return message.getExplanation();
        }
        String content = message.getContent();
        if (!StringUtils.hasText(content)) {
            return null;
        }
        String trimmed = content.trim();
        // 页面场景的 assistant content 是完整 schema，回放会迅速撑爆上下文
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            return null;
        }
        return content;
    }
}
