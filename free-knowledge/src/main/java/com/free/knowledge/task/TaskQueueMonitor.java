package com.free.knowledge.task;

import com.free.knowledge.model.vo.TaskStatsVO;
import com.free.knowledge.service.TaskService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 队列积压/失败率告警；当前输出到日志，后续可接 Prometheus/钉钉。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "knowledge.task.monitor-enabled", havingValue = "true", matchIfMissing = true)
public class TaskQueueMonitor {

    private final TaskService taskService;

    @Value("${knowledge.task.alert-queued-threshold:100}")
    private long queuedThreshold;
    @Value("${knowledge.task.alert-oldest-wait-seconds:600}")
    private long oldestWaitThreshold;
    @Value("${knowledge.task.alert-failure-rate:20}")
    private double failureRateThreshold;

    @Scheduled(fixedDelayString = "${knowledge.task.alert-interval-ms:60000}")
    public void check() {
        try {
            TaskStatsVO stats = taskService.stats();
            if (stats.getQueued() > queuedThreshold) {
                log.warn("任务队列积压: queued={}, threshold={}", stats.getQueued(), queuedThreshold);
            }
            if (stats.getOldestQueuedWaitSeconds() > oldestWaitThreshold) {
                log.warn("任务排队过久: oldestWait={}s, oldestAt={}",
                        stats.getOldestQueuedWaitSeconds(), stats.getOldestQueuedAt());
            }
            if (stats.getFailed24h() + stats.getSucceeded24h() >= 10
                    && stats.getFailureRate24h() > failureRateThreshold) {
                log.warn("任务失败率偏高: rate={}%, failed24h={}, succeeded24h={}",
                        String.format("%.1f", stats.getFailureRate24h()),
                        stats.getFailed24h(), stats.getSucceeded24h());
            }
        } catch (Exception e) {
            log.warn("任务队列监控失败: {}", e.getMessage());
        }
    }
}
