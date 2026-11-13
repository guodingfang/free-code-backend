package com.free.ai.service;
import com.free.ai.service.support.DeltaPacer;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class DeltaPacerTest {

    @Test
    void slicesContentInOrderAndSize() {
        List<String> chunks = new ArrayList<>();
        DeltaPacer pacer = new DeltaPacer(3, Duration.ofMillis(1), Duration.ofSeconds(1), 1000,
                chunk -> chunks.add(chunk), () -> false);

        assertThat(pacer.accept("abcdefgh")).isTrue();

        assertThat(String.join("", chunks)).isEqualTo("abcdefgh");
        assertThat(chunks).isNotEmpty().allMatch(chunk -> chunk.length() <= 3);
    }

    @Test
    void flushesWholeBurstWhenBacklogExceedsBufferLimit() {
        List<String> chunks = new ArrayList<>();
        DeltaPacer pacer = new DeltaPacer(2, Duration.ofMillis(100), Duration.ofSeconds(10), 4,
                chunk -> chunks.add(chunk), () -> false);

        assertThat(pacer.accept("0123456789")).isTrue();

        assertThat(chunks).containsExactly("0123456789");
    }

    @Test
    void stopsWhenSinkFails() {
        List<String> chunks = new ArrayList<>();
        DeltaPacer pacer = new DeltaPacer(2, Duration.ofMillis(1), Duration.ofSeconds(1), 1000,
                chunk -> {
                    chunks.add(chunk);
                    return false;
                }, () -> false);

        assertThat(pacer.accept("abcdef")).isFalse();
        assertThat(chunks).hasSize(1);
    }

    @Test
    void skipsPacingOnceExtraDelayBudgetIsUsed() {
        List<String> chunks = new ArrayList<>();
        DeltaPacer pacer = new DeltaPacer(1, Duration.ofMillis(50), Duration.ofMillis(60), 1000,
                chunk -> chunks.add(chunk), () -> false);

        long startedAt = System.nanoTime();
        assertThat(pacer.accept("abcde")).isTrue();
        long elapsedMs = Duration.ofNanos(System.nanoTime() - startedAt).toMillis();

        assertThat(String.join("", chunks)).isEqualTo("abcde");
        // 预算 60ms 用完后一次性下发剩余内容，不应按 50ms/字符 走满全程
        assertThat(elapsedMs).isLessThan(400);
        assertThat(chunks.get(chunks.size() - 1)).hasSizeGreaterThan(1);
    }
}
