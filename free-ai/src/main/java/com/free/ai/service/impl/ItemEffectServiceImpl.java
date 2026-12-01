package com.free.ai.service.impl;

import com.free.ai.config.AiProperties;
import com.free.ai.model.document.AiGenMetric;
import com.free.ai.model.document.AiQualityItem;
import com.free.ai.repository.AiGenMetricRepository;
import com.free.ai.repository.AiQualityItemRepository;
import com.free.ai.semantic.ItemSelector;
import com.free.ai.service.ItemEffectService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 效果回写实现。
 * <p>
 * 三个刻意的设计：
 * <ol>
 *   <li><b>只看真实流量</b>（{@code source=user}）。评测流量跑的是固定题库，
 *       同一批题反复跑会让"命中率"看起来异常稳定，从而把真实波动掩盖掉。</li>
 *   <li><b>样本不足就 pending，不给结论</b>。30 条以下的注入组，
 *       正负 2pt 完全可能是噪声 —— 而"噪声当成有效"会让系统不断固化错误项。</li>
 *   <li><b>只有变差才自动退役，且只对机械可判定的自动项</b>。变好的不自动做什么
 *       （不升权、不合并 —— 那属于强化机制，见设计文档 §21），
 *       因为"变差"的代价是不对称的：一条错项会跟着每一次生成。</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ItemEffectServiceImpl implements ItemEffectService {

    /** 观察期：项激活后至少观察 7 天再判 */
    private static final int OBSERVE_DAYS = 7;

    /** 计算基线时回看的窗口 */
    private static final int BASELINE_DAYS = 7;

    /** 一次最多扫多少条指标；与看板口径一致，避免这里变成慢查询 */
    private static final int MAX_ROWS = 2000;

    /** 默认的"不可度量"说明 */
    private static final String UNMEASURABLE_NOTE =
            "该规则没有可度量的线上错误码，单条效果无法判断；请用人工前后对比";

    private final AiQualityItemRepository itemRepository;
    private final AiGenMetricRepository metricRepository;
    private final ItemSelector selector;
    private final AiProperties properties;

    @Override
    public Map<String, Object> writebackEffects() {
        LocalDateTime now = LocalDateTime.now();
        AiProperties.Lessons config = properties.getLessons();
        int minSamples = config == null ? 30 : Math.max(1, config.getEffectMinSamples());
        double threshold = config == null ? 0.02 : config.getEffectThreshold();

        int checked = 0;
        int effective = 0;
        int noEffect = 0;
        int worse = 0;
        int pending = 0;
        int retired = 0;

        List<AiQualityItem> active =
                itemRepository.findByStatusOrderByCreatedAtDesc(AiQualityItem.STATUS_ACTIVE);
        if (active == null || active.isEmpty()) {
            return summary(0, 0, 0, 0, 0, 0);
        }
        // 一次取窗口内全部指标，避免每条项各查一次
        List<AiGenMetric> rows = safeQuery(now.minusDays(BASELINE_DAYS + OBSERVE_DAYS + 30));

        for (AiQualityItem item : active) {
            if (item.getId() == null) {
                continue;
            }
            LocalDateTime activatedAt = item.getActivatedAt() == null
                    ? item.getCreatedAt() : item.getActivatedAt();
            if (activatedAt == null || activatedAt.isAfter(now.minusDays(OBSERVE_DAYS))) {
                pending++;
                continue;
            }
            if (item.getTargetCodes() == null || item.getTargetCodes().isEmpty()) {
                // 没有目标码 = 没有可度量的对象（需求类断言在线上没有对应码）。
                // 给 unmeasurable 而不是 pending：pending 的语义是"样本还不够"，
                // 会让人一直等一个永远不会来的结论。这才是诚实的表示。
                item.setVerdict(AiQualityItem.VERDICT_UNMEASURABLE);
                if (item.getEffectNote() == null) {
                    item.setEffectNote(UNMEASURABLE_NOTE);
                }
                item.setVerdictAt(now);
                itemRepository.save(item);
                pending++;
                continue;
            }
            checked++;

            Window baseline = window(rows, activatedAt.minusDays(BASELINE_DAYS), activatedAt,
                    null, item.getTargetCodes());
            Window injected = window(rows, activatedAt, now, item.getId(), item.getTargetCodes());

            // ⚠️ 这里**不能**写 injectionCount：它的语义是「累计注入次数」，
            // 由 ItemInjectionCounter 用 $inc 维护。早先这里用窗口内样本数覆盖它，
            // 结果是这个数永远在几十上下，而"毕业"门槛是累计 500 次 —— 永远达不到。
            // 窗口内的样本数单独放进 effectSamples，两者语义不同，不能混。
            if (injected.total < minSamples || baseline.total == 0) {
                item.setVerdict(AiQualityItem.VERDICT_PENDING);
                item.setVerdictAt(now);
                item.setEffectSamples(injected.total);
                itemRepository.save(item);
                pending++;
                continue;
            }

            double baseRate = (double) baseline.hit / baseline.total;
            double effectRate = (double) injected.hit / injected.total;
            // 改善 = 目标错误率下降。用减法而不是比值：2pt 是绝对幅度，
            // 比值在低基数（0.5% → 0.3%）下会放大成"改善 40%"，读起来像重大成果。
            double delta = baseRate - effectRate;

            item.setBaselineRate(round(baseRate));
            item.setEffectRate(round(effectRate));
            item.setEffectSamples(injected.total);
            item.setVerdictAt(now);
            item.setVerdict(verdictOf(delta, threshold));
            switch (item.getVerdict()) {
                case AiQualityItem.VERDICT_EFFECTIVE -> {
                    effective++;
                    // 连续有效次数：强化（毕业）的门槛之一
                    item.setEffectiveStreak(item.getEffectiveStreak() + 1);
                }
                case AiQualityItem.VERDICT_WORSE -> {
                    worse++;
                    item.setEffectiveStreak(0);
                    // 变差即退役，但**只对机械可判定的自动项**。
                    // 人写的东西被机器悄悄关掉，比它一直无效更糟 ——
                    // 因为人会以为它还在生效。
                    if (item.autoManaged()) {
                        item.setStatus(AiQualityItem.STATUS_RETIRED);
                        item.setRetiredAt(now);
                        item.setRetiredReason("effect-regression");
                        retired++;
                    }
                }
                default -> {
                    noEffect++;
                    item.setEffectiveStreak(0);
                }
            }
            itemRepository.save(item);
            log.info("效果回写 id={} type={} 错误率 {} → {} 裁决={}", item.getId(),
                    item.getType(), item.getBaselineRate(), item.getEffectRate(), item.getVerdict());
        }
        if (retired > 0) {
            // 有项被退役，缓存必须立刻失效，否则它还会继续被注入到下一次生成
            selector.invalidate();
        }
        return summary(checked, effective, noEffect, worse, pending, retired);
    }

    /**
     * 统计一个时间窗内的「目标错误发生情况」。
     *
     * @param itemId  非空时只统计注入了这条项的样本；为空时统计全部
     * @param targets 目标码；只算**这些码**命中，不是"任意错误"
     */
    private static Window window(List<AiGenMetric> rows, LocalDateTime from,
                                 LocalDateTime to, String itemId, List<String> targets) {
        Window window = new Window();
        if (rows == null) {
            return window;
        }
        for (AiGenMetric row : rows) {
            if (!isUserTraffic(row)) {
                continue;
            }
            LocalDateTime at = row.getCreatedAt();
            if (at == null || at.isBefore(from) || !at.isBefore(to)) {
                continue;
            }
            if (itemId != null && !injected(row, itemId)) {
                continue;
            }
            window.total++;
            if (hitTarget(row, targets)) {
                window.hit++;
            }
        }
        return window;
    }

    /**
     * 是不是真实用户流量。
     * <p>
     * <b>为什么不能只判 {@code source=user}</b>：{@code source} 是后加的字段，
     * 实测 2026-12-01 库里 **287 条指标没有这个字段**（null=287 / eval=145 / user=10）。
     * 只判相等会让"字段出现之前的样本"一律缺席，而基线窗口正是"项激活前 7 天" ——
     * 一旦基线段落在更早的日子，{@code baseline.total == 0}，项就永远 pending。
     * <p>
     * 兜底判据：{@code traceId}。真实用户生成由 Agent 发起，一定带 runId / traceId；
     * free-eval 直接调生成接口，不带。
     * <p>
     * ⚠️ 一个必须说清的事实：那 287 条实测**既无 traceId、也无 conversationId / messageId，
     * 只有 1 个 userId，其中 11-21 的 164 条在 8 小时内均匀分布**（20 条/小时）——
     * 这是早期自测 / 脚本流量，不是真实用户。所以它们被判成"非用户"是符合事实的，
     * 不是这层兜底把它们误伤了。
     * <p>
     * 真正的问题在数据量：有会话的真实流量**总共只有 10 条**，
     * 而效果回写要求注入组 ≥ 30 条样本 —— 现在不可能达到。
     */
    private static boolean isUserTraffic(AiGenMetric row) {
        String source = row.getSource();
        if (AiGenMetric.SOURCE_EVAL.equals(source)) {
            return false;
        }
        if (AiGenMetric.SOURCE_USER.equals(source)) {
            return true;
        }
        // source 缺失（历史数据）：没有 traceId 的当成非用户流量，宁可少算也不把脚本流量混进基线
        return row.getTraceId() != null && !row.getTraceId().isBlank();
    }

    private static boolean injected(AiGenMetric row, String itemId) {
        return row.getLessonIds() != null && row.getLessonIds().contains(itemId);
    }

    /**
     * 这条样本是否发生了目标错误。
     * <p>
     * <b>必须按码匹配</b>：早期实现是"errorCodes 非空即算命中"，
     * 于是度量的其实是"任意错误率"，而不是"这条项针对的那个错误"。
     * 后果是任何无关错误都会稀释结论 —— 一条针对 NO_DATA_BINDING 的项，
     * 会因为别处多了几个 PROP_TYPE 而看起来"没用"。
     * <p>
     * 失败样本（超时/空响应）没有 errorCodes，天然不算命中：
     * 把它们算进来会让项永远无效，从而被误退役。
     */
    private static boolean hitTarget(AiGenMetric row, List<String> targets) {
        if (row.getErrorCodes() == null || row.getErrorCodes().isEmpty()) {
            return false;
        }
        if (targets == null || targets.isEmpty()) {
            return false;
        }
        for (String code : row.getErrorCodes()) {
            if (code != null && targets.contains(code.trim())) {
                return true;
            }
        }
        return false;
    }

    private static String verdictOf(double delta, double threshold) {
        if (delta >= threshold) {
            return AiQualityItem.VERDICT_EFFECTIVE;
        }
        if (delta <= -threshold) {
            return AiQualityItem.VERDICT_WORSE;
        }
        return AiQualityItem.VERDICT_NO_EFFECT;
    }

    private List<AiGenMetric> safeQuery(LocalDateTime since) {
        try {
            List<AiGenMetric> rows =
                    metricRepository.findTop2000ByCreatedAtAfterOrderByCreatedAtAsc(since);
            if (rows == null) {
                return List.of();
            }
            return rows.size() > MAX_ROWS ? rows.subList(rows.size() - MAX_ROWS, rows.size()) : rows;
        } catch (RuntimeException e) {
            log.warn("效果回写读取指标失败: {}", e.getMessage());
            return List.of();
        }
    }

    private static Map<String, Object> summary(int checked, int effective, int noEffect,
                                               int worse, int pending, int retired) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("checked", checked);
        result.put("effective", effective);
        result.put("noEffect", noEffect);
        result.put("worse", worse);
        result.put("pending", pending);
        result.put("retired", retired);
        return result;
    }

    private static double round(double value) {
        return Math.round(value * 10000d) / 10000d;
    }

    /** 一个时间窗的计数：total = 参与统计的样本，hit = 其中发生了目标错误的样本 */
    private static final class Window {
        private int total;
        private int hit;
    }
}
