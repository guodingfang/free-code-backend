package com.free.ai.task;

import com.free.ai.model.document.AiGenMetric;
import com.free.ai.service.EvalGrowthService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Map;

/**
 * 每日自检：把「最近 24h 的生成质量」留成一条可对比的观测。
 * <p>
 * 为什么不做「服务端跑完整评测」：断言逻辑在 {@code docs/eval} 的 Node 脚本里，
 * 在 Java 里重写一份必然与脚本漂移（两套判定谁对？）。所以这里只做**廉价、
 * 无歧义**的那部分：汇总过去 24 小时的生成指标并写日志/告警，
 * 完整评测仍由脚本跑完 publish 到 Mongo 看板。
 * <p>
 * 默认关闭（{@code ai.eval.daily.enabled=false}）：评测会消耗配额，
 * 要不要每天烧一次必须由运维显式开启。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "ai.eval.daily.enabled", havingValue = "true")
public class DailyEvalTask {

    private final EvalGrowthService evalGrowthService;

    @Value("${ai.eval.daily.alert-error-free-rate:0.6}")
    private double alertErrorFreeRate;

    /**
     * 每天 02:10 汇总前一天的质量。避开整点，减少与其他定时任务撞车。
     */
    @Scheduled(cron = "${ai.eval.daily.cron:0 10 2 * * *}")
    public void summarizeDaily() {
        Map<String, Object> summary = evalGrowthService.summary(1);
        Object samples = summary.get("sampleCount");
        Object errorFreeRate = summary.get("errorFreeRate");
        Object avgWarnings = summary.get("avgWarnings");
        Object fingerprint = summary.get("fingerprint");
        log.info("每日生成质量 日期={} 样本={} 零错率={} 平均警告={} 指纹={}",
                LocalDate.now().minusDays(1), samples, errorFreeRate, avgWarnings, fingerprint);
        if (samples instanceof Number count && count.intValue() > 0
                && errorFreeRate instanceof Number rate && rate.doubleValue() < alertErrorFreeRate) {
            log.warn("生成质量告警：昨日零错率 {} 低于阈值 {}（样本 {}），"
                            + "请检查 prompt / 组件契约是否有回退",
                    rate, alertErrorFreeRate, count);
        }
        // 留一条「自检」观测：让 growth 趋势图能看出服务确实在每天工作
        AiGenMetric marker = new AiGenMetric();
        marker.setScene("eval_daily_selfcheck");
        marker.setErrorCount(0);
        marker.setWarningCount(0);
        marker.setFingerprint(fingerprint == null ? null : String.valueOf(fingerprint));
        marker.setCreatedAt(LocalDateTime.now());
        evalGrowthService.record(marker);
    }
}
