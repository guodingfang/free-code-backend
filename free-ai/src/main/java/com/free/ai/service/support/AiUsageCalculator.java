package com.free.ai.service.support;

import com.free.ai.client.chat.ChatChunk;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * SSE 结束时的 token 统计与 usage 载荷。
 * <p>
 * 把上游 usage、修复轮 token、内容长度估算集中在这里，避免主状态机继续膨胀。
 */
public final class AiUsageCalculator {

    private AiUsageCalculator() {
    }

    public static Usage calculate(ChatChunk.Usage usage, long repairPromptTokens,
                                  long repairCompletionTokens, String content, String reasoning) {
        int prompt = usage != null && usage.getPromptTokens() != null ? usage.getPromptTokens() : 0;
        int completion = usage != null && usage.getCompletionTokens() != null
                ? usage.getCompletionTokens() : 0;
        int repairTotal = (int) Math.min(Integer.MAX_VALUE,
                repairPromptTokens + repairCompletionTokens);
        prompt += (int) Math.min(Integer.MAX_VALUE, repairPromptTokens);
        completion += (int) Math.min(Integer.MAX_VALUE, repairCompletionTokens);
        boolean estimated = usage == null || usage.getTotalTokens() == null;
        int total;
        if (usage != null && usage.getTotalTokens() != null) {
            total = usage.getTotalTokens() + repairTotal;
        } else if (prompt + completion > 0) {
            total = prompt + completion;
        } else {
            int chars = (content == null ? 0 : content.length())
                    + (reasoning == null ? 0 : reasoning.length());
            total = chars <= 0 ? 0 : Math.max(1, (chars + 1) / 2);
        }
        if (total < prompt + completion) {
            total = prompt + completion;
        }
        return new Usage(prompt, completion, total, estimated);
    }

    public static Map<String, Object> payload(Usage usage) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("promptTokens", usage.promptTokens());
        map.put("completionTokens", usage.completionTokens());
        map.put("totalTokens", usage.totalTokens());
        map.put("estimated", usage.estimated());
        return map;
    }

    public static String tokenLimitMessage(int maxTokens) {
        return "AI 输出达到长度上限（max_tokens=" + maxTokens
                + "），结果可能不完整；请缩小需求范围或分步生成后重试";
    }

    public record Usage(int promptTokens, int completionTokens, int totalTokens, boolean estimated) {
    }
}
