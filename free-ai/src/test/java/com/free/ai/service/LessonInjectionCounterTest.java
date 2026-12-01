package com.free.ai.service;

import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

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
class LessonInjectionCounterTest {

    private final MongoTemplate mongoTemplate = mock(MongoTemplate.class);

    private LessonInjectionCounter counter() {
        return new LessonInjectionCounter(mongoTemplate);
    }

    @Test
    void accumulatesWithinProcess() {
        LessonInjectionCounter counter = counter();
        counter.record(List.of("l1", "l2"));
        counter.record(List.of("l1"));

        assertThat(counter.pendingCount("l1")).isEqualTo(2L);
        assertThat(counter.pendingCount("l2")).isEqualTo(1L);
    }

    /** 落库后内存清零；下一次 flush 不会再写一遍同样的增量 */
    @Test
    void flushWritesOnceAndResets() {
        LessonInjectionCounter counter = counter();
        counter.record(List.of("l1", "l1", "l1"));

        counter.flush();
        verify(mongoTemplate, times(1))
                .updateFirst(any(Query.class), any(Update.class), eq(com.free.ai.model.document.AiGenLesson.class));
        assertThat(counter.pendingCount("l1")).isZero();

        counter.flush();
        // 没有新增量就不该再写库
        verify(mongoTemplate, times(1))
                .updateFirst(any(Query.class), any(Update.class), eq(com.free.ai.model.document.AiGenLesson.class));
    }

    /** 落库失败要把增量还回去，否则这次注入就"从没发生" */
    @Test
    void failureKeepsTheDelta() {
        when(mongoTemplate.updateFirst(any(Query.class), any(Update.class), eq(com.free.ai.model.document.AiGenLesson.class)))
                .thenThrow(new IllegalStateException("mongo down"));
        LessonInjectionCounter counter = counter();
        counter.record(List.of("l1"));

        counter.flush();

        assertThat(counter.pendingCount("l1")).isEqualTo(1L);
    }

    @Test
    void blankAndNullIdsAreIgnored() {
        LessonInjectionCounter counter = counter();
        counter.record(List.of());
        counter.record(null);
        counter.record(java.util.Arrays.asList("l1", null, " "));

        assertThat(counter.pendingCount("l1")).isEqualTo(1L);
    }
}
