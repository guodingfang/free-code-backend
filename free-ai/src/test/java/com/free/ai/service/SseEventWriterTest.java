package com.free.ai.service;
import com.free.ai.service.support.SseEventWriter;

import com.free.ai.support.AiJson;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class SseEventWriterTest {

    @Test
    void writesEventsAndCompletesOnlyOnce() throws Exception {
        SseEmitter emitter = mock(SseEmitter.class);
        SseEventWriter writer = new SseEventWriter(emitter, new AiJson());

        assertThat(writer.event("meta", Map.of("conversationId", "c1"))).isTrue();
        verify(emitter).send(any(SseEmitter.SseEventBuilder.class));

        writer.complete();
        writer.complete();
        verify(emitter, times(1)).complete();
        assertThat(writer.event("delta", Map.of("content", "x"))).isFalse();
    }

    @Test
    void sendFailureClosesWriter() throws Exception {
        SseEmitter emitter = mock(SseEmitter.class);
        doThrow(new IllegalStateException("closed"))
                .when(emitter).send(any(SseEmitter.SseEventBuilder.class));
        SseEventWriter writer = new SseEventWriter(emitter, new AiJson());

        assertThat(writer.delta("x")).isFalse();
        assertThat(writer.isClosed()).isTrue();
    }

    @Test
    void completeWithErrorIsIdempotentAndClosesWriter() throws Exception {
        SseEmitter emitter = mock(SseEmitter.class);
        SseEventWriter writer = new SseEventWriter(emitter, new AiJson());

        writer.completeWithError(new IllegalStateException("upstream"));
        writer.completeWithError(new IllegalStateException("again"));

        verify(emitter, times(1)).completeWithError(any(Throwable.class));
        assertThat(writer.isClosed()).isTrue();
        assertThat(writer.event("done", Map.of("ok", true))).isFalse();
    }
}
