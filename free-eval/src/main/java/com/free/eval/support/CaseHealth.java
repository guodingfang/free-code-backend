package com.free.eval.support;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 题库健康度：哪道题还有区分度，哪道题该退役。
 * <p>
 * <b>为什么需要它</b>：题库只增不减会逐渐失效 ——
 * 一道题的通过率长期 100%，说明它问的东西模型早就会了，它占着评测时间却不产生信息；
 * 通过率长期 0% 可能是题本身有问题（断言写错了、需求本身不可能满足）。
 * 这两种都该被看见，否则"题库有 50 条"这个数字会给人虚假的安全感。
 *
 * <h3>阈值为什么是 3 次</h3>
 * 少于 3 次无法区分"稳定"与"偶然"：一次通过就判 too_easy 会把新题误杀。
 */
public final class CaseHealth {

    /** 判"永远通过 / 永远不过"所需的最少运行次数 */
    public static final int MIN_RUNS = 3;

    public static final String HEALTHY = "healthy";
    /** 每次都过：没有区分度，建议加难度或退役 */
    public static final String TOO_EASY = "too_easy";
    /** 每次都不过：可能是题有问题，也可能是模型真不会 */
    public static final String TOO_HARD = "too_hard";
    /** 从没跑过 */
    public static final String STALE = "stale";

    private CaseHealth() {
    }

    /** 一道题的累计表现 */
    public record Stats(String caseId, String caseName, int runs, int passed,
                        int requirementTotal, int requirementPassed,
                        String lastFailingAt) {

        public double passRate() {
            return runs == 0 ? 0 : (double) passed / runs;
        }

        public double requirementRate() {
            return requirementTotal == 0 ? 0 : (double) requirementPassed / requirementTotal;
        }

        public String verdict() {
            if (runs == 0) {
                return STALE;
            }
            if (runs < MIN_RUNS) {
                // 次数不够不下结论 —— 一次通过就判 too_easy 会把新题误杀
                return HEALTHY;
            }
            if (passed == runs) {
                return TOO_EASY;
            }
            if (passed == 0) {
                return TOO_HARD;
            }
            return HEALTHY;
        }

        public Map<String, Object> toRow() {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("caseId", caseId);
            row.put("caseName", caseName);
            row.put("runs", runs);
            row.put("passed", passed);
            row.put("passRate", Math.round(passRate() * 10000d) / 10000d);
            row.put("requirementRate", Math.round(requirementRate() * 10000d) / 10000d);
            row.put("requirementTotal", requirementTotal);
            row.put("requirementPassed", requirementPassed);
            row.put("lastFailingAt", lastFailingAt);
            row.put("verdict", verdict());
            return row;
        }
    }

    /**
     * 汇总：从逐题结果算出每道题的表现。
     * <p>
     * 输入是 {@code [{caseId, caseName, usable, requirementTotal, requirementPassed, createdAt}]}，
     * 用 Map 而不是具体类型，是为了让聚合逻辑能被单测穷举而不依赖 Mongo。
     */
    public static List<Stats> aggregate(List<Map<String, Object>> rows) {
        Map<String, int[]> counters = new LinkedHashMap<>();
        Map<String, String> names = new LinkedHashMap<>();
        Map<String, String> lastFailing = new LinkedHashMap<>();

        for (Map<String, Object> row : rows) {
            String caseId = str(row.get("caseId"));
            if (caseId == null) {
                continue;
            }
            int[] counter = counters.computeIfAbsent(caseId, ignored -> new int[4]);
            counter[0]++;                                    // runs
            if (Boolean.TRUE.equals(row.get("usable"))) {
                counter[1]++;                                // passed
            }
            counter[2] += intOf(row.get("requirementTotal")); // requirementTotal
            counter[3] += intOf(row.get("requirementPassed")); // requirementPassed
            names.putIfAbsent(caseId, str(row.get("caseName")));
            if (!Boolean.TRUE.equals(row.get("usable"))) {
                String at = str(row.get("createdAt"));
                if (at != null) {
                    // 保留**最近一次**失败时间：它回答"这道题最近是不是一直没过"
                    String current = lastFailing.get(caseId);
                    if (current == null || at.compareTo(current) > 0) {
                        lastFailing.put(caseId, at);
                    }
                }
            }
        }

        List<Stats> result = new ArrayList<>();
        counters.forEach((caseId, counter) -> result.add(new Stats(
                caseId, names.get(caseId), counter[0], counter[1],
                counter[2], counter[3], lastFailing.get(caseId))));
        return result;
    }

    /**
     * 整体结论：给页面一句话。
     * <p>
     * 单独给比例不如给人话 —— "3 道题没有区分度"比"too_easy: 3"直接得多。
     */
    public static Map<String, Object> summary(List<Stats> stats) {
        int healthy = 0;
        int tooEasy = 0;
        int tooHard = 0;
        int stale = 0;
        for (Stats item : stats) {
            switch (item.verdict()) {
                case TOO_EASY -> tooEasy++;
                case TOO_HARD -> tooHard++;
                case STALE -> stale++;
                default -> healthy++;
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", stats.size());
        result.put("healthy", healthy);
        result.put("tooEasy", tooEasy);
        result.put("tooHard", tooHard);
        result.put("stale", stale);
        List<String> hints = new ArrayList<>();
        if (tooEasy > 0) {
            hints.add(tooEasy + " 道题永远通过（没有区分度，建议加难度或禁用）");
        }
        if (tooHard > 0) {
            hints.add(tooHard + " 道题永远不过（可能是题本身有问题，也可能是模型真不会）");
        }
        if (stale > 0) {
            hints.add(stale + " 道题从未跑过");
        }
        result.put("hints", hints);
        return result;
    }

    private static String str(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value);
        return text.isBlank() ? null : text;
    }

    private static int intOf(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }
}
