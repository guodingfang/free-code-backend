package com.free.ai.task;

import com.free.ai.service.LessonEffectService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 规则效果回写：把「这条规则在生效」变成「它到底有没有用」。
 * <p>
 * 为什么用定时任务：效果要等 7 天，而看板的打开时机不可控。
 * 定时任务保证"到点就算"，不必有人记得回来看。
 * <p>
 * 为什么在 03:55：与 02:10 自检、03:20 建议回写、03:40 规则挖取错开。
 * 四个任务都读同一张指标表，挤在一起时日志会互相干扰，排查成本远高于错峰。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "ai.lessons.enabled", havingValue = "true", matchIfMissing = true)
public class LessonEffectTask {

    private final LessonEffectService lessonEffectService;

    @Scheduled(cron = "${ai.lessons.effect-cron:0 55 3 * * *}")
    public void writeback() {
        try {
            Map<String, Object> result = lessonEffectService.writebackEffects();
            Object checked = result.get("checked");
            if (checked instanceof Number n && n.intValue() > 0) {
                log.info("规则效果回写：检查 {} 条，有效 {}，无效果 {}，更差 {}（自动退役 {}），待观察 {}",
                        checked, result.get("effective"), result.get("noEffect"),
                        result.get("worse"), result.get("retired"), result.get("pending"));
            }
        } catch (RuntimeException e) {
            // 回写失败不能影响别的定时任务，明天再试
            log.warn("规则效果回写失败: {}", e.getMessage());
        }
    }
}
