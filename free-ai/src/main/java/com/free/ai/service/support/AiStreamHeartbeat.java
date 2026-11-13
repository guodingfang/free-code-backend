package com.free.ai.service.support;

import reactor.core.Disposable;

import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * SSE 心跳调度与上游资源释放。
 */
public final class AiStreamHeartbeat {

    private AiStreamHeartbeat() {
    }

    public static ScheduledFuture<?> start(ScheduledExecutorService scheduler, int seconds,
                                           Runnable tick, Consumer<Exception> onError) {
        try {
            return scheduler.scheduleAtFixedRate(() -> {
                try {
                    tick.run();
                } catch (Exception e) {
                    onError.accept(e);
                }
            }, seconds, seconds, TimeUnit.SECONDS);
        } catch (Exception e) {
            onError.accept(e);
            return null;
        }
    }

    public static void cancel(ScheduledFuture<?> future) {
        if (future != null) {
            future.cancel(false);
        }
    }

    public static void dispose(Disposable disposable) {
        if (disposable != null && !disposable.isDisposed()) {
            try {
                disposable.dispose();
            } catch (Exception ignored) {
                // 客户端可能已经断开
            }
        }
    }
}
