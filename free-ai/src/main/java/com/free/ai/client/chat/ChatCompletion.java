package com.free.ai.client.chat;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 非流式补全结果（Plan、修复轮使用）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChatCompletion {

    private String content;
    private String reasoningContent;
    private String finishReason;
    private ChatChunk.Usage usage;
    private String upstreamModel;
}
