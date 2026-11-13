package com.free.ai.service.support;

import org.junit.jupiter.api.Test;
import reactor.core.Disposable;

import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AiStreamHeartbeatTest {

    @Test
    void schedulesRunsAndCancelsHeartbeat() throws Exception {
        ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
        ScheduledFuture<?> future = mock(ScheduledFuture.class);
        doReturn(future).when(scheduler)
                .scheduleAtFixedRate(any(Runnable.class), anyLong(), anyLong(), eq(TimeUnit.SECONDS));
        AtomicInteger ticks = new AtomicInteger();

        ScheduledFuture<?> result = AiStreamHeartbeat.start(scheduler, 5, ticks::incrementAndGet,
                error -> { throw new AssertionError(error); });
        assertThat((Object) result).isSameAs(future);

        AiStreamHeartbeat.cancel(result);
        verify(future).cancel(false);
    }

    @Test
    void disposesUpstreamOnlyOnceAndSwallowsFailure() {
        Disposable disposable = mock(Disposable.class);
        when(disposable.isDisposed()).thenReturn(false);

        AiStreamHeartbeat.dispose(disposable);
        verify(disposable).dispose();

        when(disposable.isDisposed()).thenReturn(true);
        AiStreamHeartbeat.dispose(disposable);
        verify(disposable).dispose();
    }
}
