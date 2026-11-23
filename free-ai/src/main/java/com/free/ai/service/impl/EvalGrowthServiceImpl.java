package com.free.ai.service.impl;

import com.free.ai.model.document.AiGenMetric;
import com.free.ai.repository.AiGenMetricRepository;
import com.free.ai.service.EvalGrowthService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 成长指标：从 {@code ai_gen_metrics} 聚合。
 * <p>
 * 设计取舍：
 * <ul>
 *   <li><b>不做增量缓存</b>：窗口内最多几千条轻量文档，全量拉回来内存计算最简单，
 *       也避免「缓存与真实数据不一致」导致的错误结论。真到十万级再加预聚合。</li>
 *   <li><b>fingerprintHash 变化必须被看见</b>：趋势里每天带指纹，
 *       前端在变化处断线。否则换模型 / 改 prompt 会被画成同一条曲线。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EvalGrowthServiceImpl implements EvalGrowthService {

    /** 「类型错误」类警告：属性用错导致渲染失败，是当前最主要的劣化来源 */
    private static final String PROP_TYPE = "PROP_TYPE";

    /**
     * 每日自检写入的 marker 场景码。
     * <p>
     * 它与真实生成混在同一集合里，但**不是生成**：聚合时必须排除，
     * 否则每个开自检的日子都会多一条「零错误样本」，把零错率抬高。
     */
    static final String SELF_CHECK_SCENE = "eval_daily_selfcheck";
    private static final String UNKNOWN_PROP = "UNKNOWN_PROP";
    private static final int MAX_WINDOW_DAYS = 180;
    private static final int MAX_ROWS = 2000;

    private final AiGenMetricRepository repository;

    @Override
    public void record(AiGenMetric metric) {
        if (metric == null) {
            return;
        }
        try {
            if (metric.getCreatedAt() == null) {
                metric.setCreatedAt(LocalDateTime.now());
            }
            repository.save(metric);
        } catch (RuntimeException e) {
            // 埋点失败绝不能影响生成主流程
            log.warn("生成指标写入失败 scene={}: {}", metric.getScene(), e.getMessage());
        }
    }

    @Override
    public Map<String, Object> summary(int days) {
        int window = clampDays(days);
        LocalDateTime since = LocalDateTime.now().minusDays(window);
        List<AiGenMetric> rows = safeQuery(since);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("windowDays", window);
        result.put("sampleCount", rows.size());
        result.put("since", since);
        if (rows.isEmpty()) {
            // 空数据不是错误：前端据此显示空态，而不是重试
            result.put("errorFreeRate", null);
            result.put("avgWarnings", null);
            result.put("propTypeRate", null);
            result.put("avgRepairRounds", null);
            result.put("fingerprintChanged", false);
            result.put("fingerprint", null);
            return result;
        }

        int errorFree = 0;
        int propTypeHits = 0;
        int totalWarnings = 0;
        int totalRepairs = 0;
        for (AiGenMetric row : rows) {
            if (row.getErrorCount() <= 0) {
                errorFree++;
            }
            totalWarnings += Math.max(0, row.getWarningCount());
            totalRepairs += Math.max(0, row.getRepairRounds());
            if (containsCode(row.getWarningCodes(), PROP_TYPE)
                    || containsCode(row.getErrorCodes(), PROP_TYPE)) {
                propTypeHits++;
            }
        }
        result.put("errorFreeRate", ratio(errorFree, rows.size()));
        result.put("avgWarnings", round((double) totalWarnings / rows.size()));
        // 「有类型问题的比例」，比单纯的 PROP_TYPE 计数更能反映劣化程度
        result.put("propTypeRate", ratio(propTypeHits, rows.size()));
        result.put("avgRepairRounds", round((double) totalRepairs / rows.size()));
        // 「具体哪些属性总出错」：按 码+路径 聚合，取前 10。
        // 没有它，统计只能告诉你「有 PROP_TYPE 问题」，说不出改哪里。
        result.put("topIssuePaths", topIssuePaths(rows, 10));
        result.put("fingerprint", rows.get(rows.size() - 1).getFingerprint());
        result.put("fingerprintChanged", distinctFingerprints(rows) > 1);
        return result;
    }

    @Override
    public Map<String, Object> trend(int days) {
        int window = clampDays(days);
        LocalDateTime since = LocalDateTime.now().minusDays(window);
        List<AiGenMetric> rows = safeQuery(since);

        // 按天聚合；TreeMap 保证日期正序，前端可直接画折线
        Map<LocalDate, List<AiGenMetric>> byDay = new TreeMap<>();
        for (AiGenMetric row : rows) {
            LocalDate day = row.getCreatedAt() == null
                    ? LocalDate.now() : row.getCreatedAt().toLocalDate();
            byDay.computeIfAbsent(day, key -> new ArrayList<>()).add(row);
        }

        List<Map<String, Object>> points = new ArrayList<>();
        for (Map.Entry<LocalDate, List<AiGenMetric>> entry : byDay.entrySet()) {
            List<AiGenMetric> dayRows = entry.getValue();
            int errorFree = 0;
            int propTypeHits = 0;
            int totalWarnings = 0;
            for (AiGenMetric row : dayRows) {
                if (row.getErrorCount() <= 0) {
                    errorFree++;
                }
                totalWarnings += Math.max(0, row.getWarningCount());
                if (containsCode(row.getWarningCodes(), PROP_TYPE)
                        || containsCode(row.getErrorCodes(), PROP_TYPE)) {
                    propTypeHits++;
                }
            }
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("date", entry.getKey().toString());
            point.put("sampleCount", dayRows.size());
            point.put("errorFreeRate", ratio(errorFree, dayRows.size()));
            point.put("avgWarnings", round((double) totalWarnings / dayRows.size()));
            point.put("propTypeRate", ratio(propTypeHits, dayRows.size()));
            point.put("fingerprintHash", dayRows.get(dayRows.size() - 1).getFingerprint());
            points.add(point);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("windowDays", window);
        result.put("sampleCount", rows.size());
        result.put("points", points);
        // 窗口内出现过几个不同指纹：>1 说明中间有环境变更，前端需断线
        result.put("fingerprintChanged", distinctFingerprints(rows) > 1);
        return result;
    }

    private List<AiGenMetric> safeQuery(LocalDateTime since) {
        try {
            List<AiGenMetric> rows =
                    repository.findTop2000ByCreatedAtAfterOrderByCreatedAtAsc(since);
            if (rows == null) {
                return List.of();
            }
            // 每日自检留下的 marker 不是「一次生成」，混进来会虚高零错率：
            // marker 恒为 0 错误，而样本数每个有真实生成的日子会多 1 条。
            // 连续开一个月，零错率会被抬高一截，看起来「质量变好了」—— 假象比没数据更糟。
            return rows.stream()
                    .filter(row -> !SELF_CHECK_SCENE.equals(row.getScene()))
                    .toList();
        } catch (RuntimeException e) {
            log.warn("生成指标查询失败: {}", e.getMessage());
            return List.of();
        }
    }

    private static int distinctFingerprints(List<AiGenMetric> rows) {
        return (int) rows.stream()
                .map(AiGenMetric::getFingerprint)
                .filter(fp -> fp != null && !fp.isBlank())
                .distinct()
                .count();
    }

    private static boolean containsCode(List<String> codes, String target) {
        return codes != null && codes.contains(target);
    }

    /**
     * 聚合「码 + 属性路径」出现次数，返回出现最多的前 N 项。
     * <p>
     * 这是把观测接到改进上的关键一步：{@code propTypeRate} 只回答「有多少生成有类型问题」，
     * 而这个列表回答「该改哪几个属性 / 哪几条提示词规则」。
     *
     * @return {@code [{item, count}]}，item 形如 {@code "PROP_TYPE props.configField"}
     */
    private static List<Map<String, Object>> topIssuePaths(List<AiGenMetric> rows, int limit) {
        Map<String, Integer> counter = new LinkedHashMap<>();
        for (AiGenMetric row : rows) {
            if (row.getIssuePaths() == null) {
                continue;
            }
            for (String item : row.getIssuePaths()) {
                if (item == null || item.isBlank()) {
                    continue;
                }
                counter.merge(item, 1, Integer::sum);
            }
        }
        return counter.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .limit(limit)
                .map(entry -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("item", entry.getKey());
                    item.put("count", entry.getValue());
                    return item;
                })
                .toList();
    }

    private static int clampDays(int days) {
        return Math.max(1, Math.min(days <= 0 ? 7 : days, MAX_WINDOW_DAYS));
    }

    private static double ratio(int part, int total) {
        return total <= 0 ? 0.0 : round((double) part / total);
    }

    private static double round(double value) {
        return BigDecimal.valueOf(value).setScale(4, RoundingMode.HALF_UP).doubleValue();
    }
}
