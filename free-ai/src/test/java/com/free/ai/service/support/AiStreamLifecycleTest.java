package com.free.ai.service.support;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class AiStreamLifecycleTest {

    @Test
    void disconnectAndTimeoutBothAbort() {
        SseEmitter emitter = mock(SseEmitter.class);
        boolean[] aborted = {false};

        AiStreamLifecycle.register(emitter, () -> aborted[0] = true);

        ArgumentCaptor<Runnable> completion = ArgumentCaptor.forClass(Runnable.class);
        ArgumentCaptor<Consumer<Throwable>> error = ArgumentCaptor.forClass(Consumer.class);
        ArgumentCaptor<Runnable> timeout = ArgumentCaptor.forClass(Runnable.class);
        verify(emitter).onCompletion(completion.capture());
        verify(emitter).onError(error.capture());
        verify(emitter).onTimeout(timeout.capture());

        completion.getValue().run();
        assertThat(aborted[0]).isTrue();

        aborted[0] = false;
        timeout.getValue().run();
        assertThat(aborted[0]).isTrue();

        aborted[0] = false;
        error.getValue().accept(new IllegalStateException("disconnect"));
        assertThat(aborted[0]).isTrue();
    }
}
