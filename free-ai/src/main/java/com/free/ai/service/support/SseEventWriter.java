package com.free.ai.service.support;

import com.free.ai.support.AiJson;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * SseEmitter 的串行写入封装。
 * <p>
 * 上游 chunk 回调与心跳线程可能同时发送；这里统一加锁，并保证 complete 只执行一次。
 * 使用 AI 专用 ObjectMapper，避免 MVC 的 Long→String 规则影响 usage 等数字字段。
 */
public class SseEventWriter {

    private final SseEmitter emitter;
    private final AiJson aiJson;
    private final Object lock = new Object();
    private final AtomicBoolean completed = new AtomicBoolean(false);
    private volatile boolean closed = false;

    public SseEventWriter(SseEmitter emitter, AiJson aiJson) {
        this.emitter = emitter;
        this.aiJson = aiJson;
    }

    public boolean event(String name, Object data) {
        if (closed) {
            return false;
        }
        String json;
        try {
            json = aiJson.write(data);
        } catch (Exception e) {
            closed = true;
            return false;
        }
        try {
            synchronized (lock) {
                if (closed) {
                    return false;
                }
                emitter.send(SseEmitter.event().name(name).data(json, MediaType.TEXT_PLAIN));
            }
            return true;
        } catch (Exception e) {
            closed = true;
            return false;
        }
    }

    public boolean reasoning(String content) {
        return event("reasoning", Map.of("content", content));
    }

    public boolean delta(String content) {
        return event("delta", Map.of("content", content));
    }

    public boolean ping() {
        return event("ping", Map.of());
    }

    public boolean isClosed() {
        return closed;
    }

    public void complete() {
        if (completed.compareAndSet(false, true)) {
            closed = true;
            synchronized (lock) {
                try {
                    emitter.complete();
                } catch (Exception ignored) {
                    // 客户端可能已经断开
                }
            }
        }
    }

    public void completeWithError(Throwable throwable) {
        if (completed.compareAndSet(false, true)) {
            closed = true;
            synchronized (lock) {
                try {
                    emitter.completeWithError(throwable);
                } catch (Exception ignored) {
                    // 客户端可能已经断开
                }
            }
        }
    }
}
