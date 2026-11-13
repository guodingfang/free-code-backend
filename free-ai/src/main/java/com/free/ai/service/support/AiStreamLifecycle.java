package com.free.ai.service.support;

import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * SSE 客户端完成/错误/超时回调，统一收敛到 abort。
 */
public final class AiStreamLifecycle {

    private AiStreamLifecycle() {
    }

    public static void register(SseEmitter emitter, Runnable abort) {
        emitter.onCompletion(abort);
        emitter.onError(throwable -> abort.run());
        emitter.onTimeout(abort);
    }
}
