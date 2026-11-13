package com.free.ai.service.support;

import java.time.Duration;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/**
 * delta 事件匀速器。
 * <p>
 * 上游 token 往往成批到达（一次 chunk 可能有几十个字符），直接转发会让前端瞬间刷满。
 * 这里把内容先放进缓冲区，再按 {@code chunkChars / interval} 的速率切片发送。
 * <ul>
 *   <li>上游本来就比目标速率慢时不额外等待（{@code nextEmitNanos} 已过期）；</li>
 *   <li>累计额外延迟达到 {@code maxExtraDelay} 或积压超过 {@code maxBufferChars} 时，
 *       立刻把剩余内容一次性发完，避免拖慢整体耗时；</li>
 *   <li>发送失败（客户端断开）立即返回 false，由调用方收尾。</li>
 * </ul>
 * 该类不是线程安全的：只在同一条订阅线程上调用。
 */
public class DeltaPacer {

    private final int chunkChars;
    private final long intervalNanos;
    private final long maxExtraDelayNanos;
    private final int maxBufferChars;
    private final Predicate<String> sink;
    private final BooleanSupplier closed;

    private final StringBuilder pending = new StringBuilder();
    private long nextEmitNanos;
    private long extraDelayNanos;

    public DeltaPacer(int chunkChars, Duration interval, Duration maxExtraDelay, int maxBufferChars,
                      Predicate<String> sink, BooleanSupplier closed) {
        this.chunkChars = Math.max(1, chunkChars);
        this.intervalNanos = Math.max(1L, interval == null ? 0L : interval.toNanos());
        this.maxExtraDelayNanos = maxExtraDelay == null ? 0L : Math.max(0L, maxExtraDelay.toNanos());
        this.maxBufferChars = Math.max(this.chunkChars, maxBufferChars);
        this.sink = sink;
        this.closed = closed;
    }

    /**
     * 追加一段内容并按节奏发送。
     *
     * @return false 表示发送失败（客户端断开），调用方应终止流
     */
    public boolean accept(String content) {
        if (content == null || content.isEmpty()) {
            return !closed.getAsBoolean();
        }
        pending.append(content);
        return drain();
    }

    /** 缓冲区中尚未发送的字符数（测试用） */
    int pendingChars() {
        return pending.length();
    }

    private boolean drain() {
        while (pending.length() > 0) {
            if (closed.getAsBoolean()) {
                pending.setLength(0);
                return false;
            }
            long now = System.nanoTime();
            if (pending.length() > maxBufferChars || extraDelayNanos >= maxExtraDelayNanos) {
                return flushAll(now);
            }

            long waitNanos = nextEmitNanos - now;
            if (waitNanos > 0) {
                long budgetLeft = maxExtraDelayNanos - extraDelayNanos;
                long sleepNanos = Math.min(waitNanos, budgetLeft);
                if (sleepNanos > 0) {
                    sleepNanos(sleepNanos);
                    extraDelayNanos += sleepNanos;
                    now = System.nanoTime();
                }
                if (waitNanos > sleepNanos && extraDelayNanos >= maxExtraDelayNanos) {
                    // 延迟预算已用完，剩余内容直接发完
                    return flushAll(now);
                }
            }

            int size = Math.min(chunkChars, pending.length());
            String part = pending.substring(0, size);
            pending.delete(0, size);
            if (!sink.test(part)) {
                pending.setLength(0);
                return false;
            }
            nextEmitNanos = Math.max(now, nextEmitNanos) + intervalNanos;
        }
        return true;
    }

    private boolean flushAll(long now) {
        String rest = pending.toString();
        pending.setLength(0);
        nextEmitNanos = now;
        return rest.isEmpty() || sink.test(rest);
    }

    private void sleepNanos(long nanos) {
        long millis = nanos / 1_000_000L;
        int rest = (int) (nanos % 1_000_000L);
        try {
            Thread.sleep(millis, rest);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
