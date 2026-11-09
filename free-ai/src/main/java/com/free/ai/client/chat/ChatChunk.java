package com.free.ai.client.chat;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChatChunk {

    private String content;
    private String reasoningContent;
    private String finishReason;
    private Usage usage;
    private String upstreamModel;
    /** 收到 data: [DONE] */
    private boolean done;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Usage {
        private Integer promptTokens;
        private Integer completionTokens;
        private Integer totalTokens;
    }
}
