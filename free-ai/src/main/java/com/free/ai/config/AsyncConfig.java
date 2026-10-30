package com.free.ai.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

@Configuration
public class AsyncConfig {

    @Bean(name = "aiHeartbeatScheduler", destroyMethod = "shutdown")
    public ScheduledExecutorService aiHeartbeatScheduler() {
        ThreadFactory factory = new ThreadFactory() {
            private final AtomicInteger seq = new AtomicInteger();

            @Override
            public Thread newThread(Runnable runnable) {
                Thread thread = new Thread(runnable, "ai-heartbeat-" + seq.incrementAndGet());
                thread.setDaemon(true);
                return thread;
            }
        };
        return Executors.newScheduledThreadPool(1, factory);
    }

    /**
     * 全局并发上限：本地信号量，不跨实例；多实例时每个实例各 50。
     */
    @Bean(name = "aiStreamSemaphore")
    public Semaphore aiStreamSemaphore(AiProperties properties) {
        int permits = Math.max(1, properties.getLimits().getMaxConcurrentStreams());
        return new Semaphore(permits, true);
    }
}
