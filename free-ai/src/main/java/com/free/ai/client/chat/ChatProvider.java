package com.free.ai.client.chat;

import reactor.core.publisher.Flux;

public interface ChatProvider {

    Flux<ChatChunk> stream(ChatRequest request);

    /**
     * 非流式补全：Plan 生成与生成后的修复轮使用。
     * <p>
     * 调用方在 Servlet 线程中同步等待；超时由 provider 配置决定。
     */
    ChatCompletion complete(ChatRequest request);
}
