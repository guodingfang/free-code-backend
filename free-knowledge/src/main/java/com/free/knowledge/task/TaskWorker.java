package com.free.knowledge.task;

import com.free.knowledge.model.entity.RqTask;
import com.free.knowledge.service.TaskHandler;
import com.free.knowledge.service.TaskService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 知识域任务 Worker：DB 队列 + 租约，单实例轮询执行。
 * <p>
 * 每个 tick 最多 claim {@code knowledge.task.max-per-round} 条，交给
 * {@code knowledge.task.executor-threads} 个线程执行；并发度由信号量卡住，
 * 所以不会出现「领了一堆任务在队列里等租约过期」。
 * 多实例之间天然靠 {@code FOR UPDATE SKIP LOCKED} 互斥。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "knowledge.task.worker-enabled", havingValue = "true", matchIfMissing = true)
public class TaskWorker {

    private final TaskService taskService;
    private final java.util.List<TaskHandler> handlers;

    @Value("${knowledge.task.lease-seconds:300}")
    private long leaseSeconds;

    @Value("${knowledge.task.max-per-round:4}")
    private int maxPerRound;

    @Value("${knowledge.task.executor-threads:2}")
    private int executorThreads;

    /** 限定在「正在执行」的任务数，避免无限领任务把租约耗光 */
    private Semaphore slots;
    private ExecutorService executor;

    @PostConstruct
    void init() {
        int threads = Math.max(1, executorThreads);
        this.slots = new Semaphore(threads);
        this.executor = Executors.newFixedThreadPool(threads, runnable -> {
            Thread thread = new Thread(runnable, "knowledge-task-worker");
            thread.setDaemon(true);
            return thread;
        });
        log.info("任务 Worker 就绪: threads={}, maxPerRound={}, lease={}s", threads, maxPerRound, leaseSeconds);
    }

    @PreDestroy
    void shutdown() {
        if (executor == null) {
            return;
        }
        executor.shutdown();
        try {
            if (!executor.awaitTermination(10, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    @Scheduled(fixedDelayString = "${knowledge.task.worker-interval-ms:5000}")
    public void poll() {
        Map<String, TaskHandler> byType = handlers.stream()
                .collect(Collectors.toMap(TaskHandler::taskType, Function.identity(), (a, b) -> a));
        int claimed = 0;
        while (claimed < Math.max(1, maxPerRound) && slots.tryAcquire()) {
            RqTask task;
            try {
                task = taskService.claim("worker-" + UUID.randomUUID(), Duration.ofSeconds(leaseSeconds));
            } catch (Exception e) {
                slots.release();
                log.warn("任务 claim 失败: {}", e.getMessage());
                return;
            }
            if (task == null) {
                slots.release();
                return;
            }
            claimed++;
            RqTask anchored = task;
            executor.submit(() -> {
                try {
                    execute(anchored, byType);
                } finally {
                    slots.release();
                }
            });
        }
    }

    private void execute(RqTask task, Map<String, TaskHandler> byType) {
        if (Integer.valueOf(1).equals(task.getCancelRequested())) {
            taskService.markCancelled(task.getId());
            return;
        }
        TaskHandler handler = byType.get(task.getTaskType());
        if (handler == null) {
            taskService.markFailed(task.getId(), "没有任务处理器: " + task.getTaskType());
            return;
        }
        long start = System.currentTimeMillis();
        try {
            handler.execute(task);
            taskService.markSucceeded(task.getId());
            log.info("任务执行成功: id={}, type={}, bizId={}, latency={}ms",
                    task.getId(), task.getTaskType(), task.getBizId(), System.currentTimeMillis() - start);
        } catch (Exception e) {
            log.warn("任务执行失败: id={}, type={}, bizId={}, error={}",
                    task.getId(), task.getTaskType(), task.getBizId(), e.getMessage(), e);
            taskService.markFailed(task.getId(), e.getMessage());
        }
    }
}
