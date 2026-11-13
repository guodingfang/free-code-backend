package com.free.knowledge.task;

import com.free.knowledge.model.entity.RqTask;
import com.free.knowledge.service.TaskHandler;
import com.free.knowledge.service.TaskService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 知识域任务 Worker：DB 队列 + 租约，单实例轮询执行。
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

    @Scheduled(fixedDelayString = "${knowledge.task.worker-interval-ms:5000}")
    public void poll() {
        Map<String, TaskHandler> byType = handlers.stream()
                .collect(Collectors.toMap(TaskHandler::taskType, Function.identity(), (a, b) -> a));
        RqTask task;
        try {
            task = taskService.claim("worker-" + UUID.randomUUID(), Duration.ofSeconds(leaseSeconds));
        } catch (Exception e) {
            log.warn("任务 claim 失败: {}", e.getMessage());
            return;
        }
        if (task == null) {
            return;
        }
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
