package com.free.knowledge.task;

import com.free.knowledge.service.TaskService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 任务表保留策略：定期清理已完成/已取消的历史任务。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "knowledge.task.cleanup-enabled", havingValue = "true", matchIfMissing = true)
public class TaskMaintenance {

    private final TaskService taskService;

    @Value("${knowledge.task.retention-days:7}")
    private int retentionDays;

    @Scheduled(cron = "${knowledge.task.cleanup-cron:0 0 3 * * ?}")
    public void cleanup() {
        try {
            int deleted = taskService.cleanupFinished(retentionDays);
            if (deleted > 0) {
                log.info("清理历史任务: deleted={}, retentionDays={}", deleted, retentionDays);
            }
        } catch (Exception e) {
            log.warn("清理历史任务失败: {}", e.getMessage());
        }
    }
}
