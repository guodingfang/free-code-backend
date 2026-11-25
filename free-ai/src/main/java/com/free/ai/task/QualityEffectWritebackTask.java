package com.free.ai.task;

import com.free.ai.service.QualitySuggestionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 建议效果回写：把「采纳了」变成「有没有用」。
 * <p>
 * 这是整个自成长闭环最容易漏的一环。绝大多数"自成长"都断在采纳那一步——
 * 下次看到同样的失败，没法判断上次的改动到底有没有效果，
 * 于是"成长"退化成"凭记忆反复试"。
 * <p>
 * 为什么用定时任务而不是在页面里算：效果要等 7 天，而看板的打开时机不可控。
 * 定时任务保证"到点就算"，人不必记得回来看。
 * <p>
 * 开销：只读 Mongo + 一次聚合，**不调模型**。默认开启。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "ai.quality.effect.enabled", havingValue = "true",
        matchIfMissing = true)
public class QualityEffectWritebackTask {

    private final QualitySuggestionService qualitySuggestionService;

    /**
     * 每天 03:20 回写。避开 02:10 的每日自检，两个任务都读指标表，
     * 错开可以减少同一时刻的查询压力（也避免日志里两条任务互相干扰排查）。
     */
    @Scheduled(cron = "${ai.quality.effect.cron:0 20 3 * * *}")
    public void writeback() {
        try {
            Map<String, Object> result = qualitySuggestionService.writebackEffects();
            Object checked = result.get("checked");
            if (checked instanceof Number n && n.intValue() > 0) {
                log.info("建议效果回写：检查 {} 条，有效 {}，无效果 {}，更差 {}",
                        checked, result.get("effective"), result.get("noEffect"),
                        result.get("worse"));
            }
        } catch (RuntimeException e) {
            // 回写失败不能影响别的定时任务，下次再试
            log.warn("建议效果回写失败: {}", e.getMessage());
        }
    }
}
