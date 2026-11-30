package com.free.ai.task;

import com.free.ai.service.LessonMinerService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 每日挖取：把"昨天犯了什么错"变成"明天少犯"。
 * <p>
 * 为什么放在 03:40：避开 02:10 的每日自检与 03:20 的建议效果回写。
 * 三个任务都读指标表，错峰可以让"某天日志里三条任务互相干扰"这种排查不会再发生。
 * <p>
 * 开销：只读 Mongo + 一次 free-eval 只读调用 + 写几张规则表，**不调模型**。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "ai.lessons.enabled", havingValue = "true", matchIfMissing = true)
public class LessonMineTask {

    private final LessonMinerService lessonMinerService;

    @Scheduled(cron = "${ai.lessons.mine-cron:0 40 3 * * *}")
    public void mine() {
        try {
            Map<String, Object> result = lessonMinerService.mine(0);
            Object created = result.get("created");
            Object refreshed = result.get("refreshed");
            if ((created instanceof Number c && c.intValue() > 0)
                    || (refreshed instanceof Number r && r.intValue() > 0)) {
                log.info("规则挖取：新增 {}，刷新 {}，跳过 {}，候选 {}",
                        created, refreshed, result.get("skipped"), result.get("candidates"));
            }
        } catch (RuntimeException e) {
            // 挖取失败不能影响别的定时任务，明天再试
            log.warn("规则挖取失败: {}", e.getMessage());
        }
    }
}
