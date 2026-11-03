package com.free.ai.model.vo;

import lombok.Builder;
import lombok.Data;

import java.util.List;

@Data
@Builder
public class AiConfigVO {

    private boolean enabled;
    private String reason;
    private String provider;
    private String defaultModel;
    private List<String> models;
    private List<Scene> scenes;
    private Stream stream;
    private Limits limits;

    @Data
    @Builder
    public static class Scene {
        private String code;
        private String name;
        private String model;
        private boolean jsonMode;
        /** 该场景单次请求的输出 token 上限（max_tokens，含 reasoning） */
        private Integer maxTokens;
    }

    @Data
    @Builder
    public static class Stream {
        private int heartbeatSeconds;
        private long timeoutSeconds;
        /** 是否对 delta 事件做匀速输出 */
        private boolean throttleEnabled;
        private int chunkChars;
        private long intervalMs;
        private long maxExtraDelayMs;
    }

    @Data
    @Builder
    public static class Limits {
        private int maxInputChars;
        private int maxContextBytes;
        private int dailyRequests;
        private long dailyTokens;
    }
}
