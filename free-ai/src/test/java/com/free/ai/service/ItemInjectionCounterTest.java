package com.free.ai.service;

import com.free.ai.model.document.AiQualityItem;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 注入计数器。
 * <p>
 * 它存在的唯一理由：{@code injectionCount} 必须是**累计值**。
 * 早先效果回写每次用窗口内样本数覆盖它，于是这个数永远在几十上下，
 * 而"毕业"的门槛是累计 500 次 —— 一个永远达不到的门槛等于没有门槛。
 * 而且累计值无法从历史回填，所以必须在第一次注入时就做对。
 */
class ItemInjectionCounterTest {

    private final MongoTemplate mongoTemplate = mock(MongoTemplate.class);

    private ItemInjectionCounter counter() {
        return new ItemInjectionCounter(mongoTemplate);
    }

    @Test
    void accumulatesWithinProcess() {
        ItemInjectionCounter counter = counter();
        counter.record(List.of("i1", "i2"));
        counter.record(List.of("i1"));

        assertThat(counter.pendingCount("i1")).isEqualTo(2L);
        assertThat(counter.pendingCount("i2")).isEqualTo(1L);
    }

    /** 落库后内存清零；下一次 flush 不会再写一遍同样的增量 */
    @Test
    void flushWritesOnceAndResets() {
        ItemInjectionCounter counter = counter();
        counter.record(List.of("i1", "i1", "i1"));

        counter.flush();
        verify(mongoTemplate, times(1))
                .updateFirst(any(), any(), eq(AiQualityItem.class));
        assertThat(counter.pendingCount("i1")).isZero();

        counter.flush();
        // 没有新增量就不该再写库
        verify(mongoTemplate, times(1))
                .updateFirst(any(), any(), eq(AiQualityItem.class));
    }

    /** 落库失败要把增量还回去，否则这次注入就"从没发生" */
    @Test
    void failureKeepsTheDelta() {
        when(mongoTemplate.updateFirst(any(), any(), eq(AiQualityItem.class)))
                .thenThrow(new IllegalStateException("mongo down"));
        ItemInjectionCounter counter = counter();
        counter.record(List.of("i1"));

        counter.flush();

        assertThat(counter.pendingCount("i1")).isEqualTo(1L);
    }

    @Test
    void blankAndNullIdsAreIgnored() {
        ItemInjectionCounter counter = counter();
        counter.record(List.of());
        counter.record(null);
        counter.record(java.util.Arrays.asList("i1", null, " "));

        assertThat(counter.pendingCount("i1")).isEqualTo(1L);
    }
}
