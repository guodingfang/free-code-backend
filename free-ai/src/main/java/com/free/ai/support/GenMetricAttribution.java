package com.free.ai.support;

import com.free.ai.model.document.AiGenMetric;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 失败归因：把「这条没过」翻译成「该往哪个方向改」。
 * <p>
 * 为什么必须有它：没有归因，看板只能告诉你「失败 30%」，改起来全靠猜——
 * 于是所有人都会去调 prompt，而真正的原因可能是资源没同步、或者只是超时。
 * 归因把一次失败路由到**不同的责任方**，这是"自动成长"能成立的前提。
 * <p>
 * 六个桶与责任方：
 * <pre>
 *  STRUCTURE   结构不合schema        → 改提示词 / 加固校验
 *  CONTRACT    契约声明错            → 修组件契约（reconcile）
 *  REQUIREMENT 需求理解偏差          → 提变体 / 补用例
 *  RESOURCE    资源不可解析/未绑定   → 资源维护方补录（不该算生成侧的问题）
 *  TIMEOUT     超时                  → 预算/性能
 *  RANDOM      空输出、上游异常、取消 → 重试 / 排查上游
 * </pre>
 * 归因是**互斥**的：一条样本只进一个桶，否则各桶之和会大于失败总数，
 * 页面上的占比就永远是错的。
 */
public final class GenMetricAttribution {

    public static final String STRUCTURE = "structure";
    public static final String CONTRACT = "contract";
    public static final String REQUIREMENT = "requirement";
    public static final String RESOURCE = "resource";
    public static final String TIMEOUT = "timeout";
    public static final String RANDOM = "random";

    /** 页面展示顺序：从"最该动手改"到"最可能自愈" */
    public static final List<String> BUCKETS =
            List.of(STRUCTURE, CONTRACT, REQUIREMENT, RESOURCE, TIMEOUT, RANDOM);

    private static final List<String> CONTRACT_CODES =
            List.of("PROP_TYPE", "UNKNOWN_PROP", "CONTRACT_MISSING");

    private static final List<String> RESOURCE_CODES =
            List.of("MISSING_RESOURCE", "RESOURCE_UNREACHABLE", "UNRESOLVED_RESOURCE");

    private GenMetricAttribution() {
    }

    /**
     * 判断一条观测该进哪个桶；成功且零错误返回 {@code null}（不进任何桶）。
     * <p>
     * 优先级是刻意的：先看 outcome（没拿到结果就谈不上校验），
     * 再看资源类错误（那通常不是模型写错，而是数据没同步），最后才归到结构/契约。
     */
    public static String of(AiGenMetric metric) {
        if (metric == null) {
            return null;
        }
        String outcome = metric.getOutcome();
        if (AiGenMetric.OUTCOME_TIMEOUT.equals(outcome)) {
            return TIMEOUT;
        }
        if (AiGenMetric.OUTCOME_EMPTY.equals(outcome)
                || AiGenMetric.OUTCOME_ERROR.equals(outcome)
                || AiGenMetric.OUTCOME_CANCELLED.equals(outcome)) {
            return RANDOM;
        }
        // 到这里是 success（老数据 outcome=null 也按成功处理）
        List<String> errors = metric.getErrorCodes();
        if (errors == null || errors.isEmpty()) {
            return null;
        }
        if (containsAny(errors, RESOURCE_CODES)) {
            return RESOURCE;
        }
        if (containsAny(errors, CONTRACT_CODES)) {
            return CONTRACT;
        }
        // 有错误但没识别出更具体的类型：归结构。宁可粗一点，也不能丢样本。
        return STRUCTURE;
    }

    /**
     * 把一批观测聚合成「桶 → 条数 + 证据」。
     * <p>
     * 证据用错误码频次或失败摘要，让页面能直接下钻到"具体哪类问题"，
     * 而不是只给一个百分比。
     */
    public static Map<String, Object> aggregate(List<AiGenMetric> rows) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String bucket : BUCKETS) {
            counts.put(bucket, 0);
        }
        Map<String, Map<String, Integer>> evidence = new LinkedHashMap<>();
        int attributed = 0;
        for (AiGenMetric row : rows) {
            String bucket = of(row);
            if (bucket == null) {
                continue;
            }
            attributed++;
            counts.merge(bucket, 1, Integer::sum);
            Map<String, Integer> items = evidence.computeIfAbsent(bucket, key -> new LinkedHashMap<>());
            String key = evidenceKey(row);
            if (key != null) {
                items.merge(key, 1, Integer::sum);
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("attributed", attributed);
        result.put("counts", counts);
        // 每个桶给前 5 条证据：太多会让页面变成一堵字墙
        Map<String, Object> topEvidence = new LinkedHashMap<>();
        evidence.forEach((bucket, items) -> topEvidence.put(bucket, topN(items, 5)));
        result.put("evidence", topEvidence);
        return result;
    }

    /** 证据键：失败样本用错误摘要（含码），成功但有错用第一个错误码 */
    private static String evidenceKey(AiGenMetric row) {
        if (row.getErrorMessage() != null && !row.getErrorMessage().isBlank()) {
            return row.getErrorMessage();
        }
        List<String> errors = row.getErrorCodes();
        return errors == null || errors.isEmpty() ? null : errors.get(0);
    }

    private static List<Map<String, Object>> topN(Map<String, Integer> counter, int limit) {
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

    private static boolean containsAny(List<String> codes, List<String> targets) {
        for (String target : targets) {
            if (codes.contains(target)) {
                return true;
            }
        }
        return false;
    }
}
