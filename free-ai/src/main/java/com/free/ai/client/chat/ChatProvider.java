package com.free.ai.client.chat;

import reactor.core.publisher.Flux;

import java.time.Duration;

public interface ChatProvider {

    Flux<ChatChunk> stream(ChatRequest request);

    /**
     * 非流式补全：Plan 生成与生成后的修复轮使用。
     * <p>
     * 调用方在 Servlet 线程中同步等待；超时由 provider 配置决定。
     */
    ChatCompletion complete(ChatRequest request);

    /**
     * 带显式超时的非流式补全。
     * <p>
     * 为什么需要它：修复轮在整条 SSE 的时间预算**内部**执行，
     * 如果仍用 provider 的整体超时（与 SSE 总超时同量级），
     * 一次慢修复就能把总预算吃光，表现为 SSE 直接超时、前端什么都收不到。
     * 调用方传入「剩余预算」，保证修复不会越过总超时。
     * <p>
     * 默认实现忽略超时以便旧实现（含测试替身）无需改动。
     *
     * @param timeout 本次调用的超时；null 表示用 provider 默认值
     */
    default ChatCompletion complete(ChatRequest request, Duration timeout) {
        return complete(request);
    }
}
