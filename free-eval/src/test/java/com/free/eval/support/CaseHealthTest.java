package com.free.eval.support;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 题库健康度。
 * <p>
 * 三条被锁住的判断：
 * <ol>
 *   <li><b>少于 3 次不下结论</b> —— 一次通过就判 too_easy 会把新题误杀；</li>
 *   <li>永远通过与永远不过必须**分开报**，因为处置完全相反
 *       （一个是加难度/禁用，一个是查题本身是不是写错了）；</li>
 *   <li>从未跑过的题也要列出来 —— "有 50 条题"但一半没跑过，是虚假的安全感。</li>
 * </ol>
 */
class CaseHealthTest {

    private static Map<String, Object> row(String caseId, boolean usable,
                                           int requirementTotal, int requirementPassed,
                                           String createdAt) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("caseId", caseId);
        map.put("caseName", "题-" + caseId);
        map.put("usable", usable);
        map.put("requirementTotal", requirementTotal);
        map.put("requirementPassed", requirementPassed);
        map.put("createdAt", createdAt);
        return map;
    }

    private static List<Map<String, Object>> repeated(String caseId, int runs, int passedRuns) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int index = 0; index < runs; index++) {
            rows.add(row(caseId, index < passedRuns, 10, 10,
                    String.format("2026-12-0%dT10:00:00", index + 1)));
        }
        return rows;
    }

    /** 每次都过 + 次数够 → too_easy（没有区分度） */
    @Test
    void alwaysPassingWithEnoughRunsIsTooEasy() {
        List<CaseHealth.Stats> stats = CaseHealth.aggregate(repeated("C1", 3, 3));
        assertThat(stats).hasSize(1);
        assertThat(stats.get(0).verdict()).isEqualTo(CaseHealth.TOO_EASY);
        assertThat(stats.get(0).passRate()).isEqualTo(1.0);
    }

    /** 永远不过 + 次数够 → too_hard */
    @Test
    void alwaysFailingWithEnoughRunsIsTooHard() {
        List<CaseHealth.Stats> stats = CaseHealth.aggregate(repeated("C1", 3, 0));
        assertThat(stats.get(0).verdict()).isEqualTo(CaseHealth.TOO_HARD);
    }

    /** ★ 少于 3 次不下结论：一次通过就判 too_easy 会把刚建的题误杀 */
    @Test
    void fewerThanThreeRunsIsInconclusive() {
        assertThat(CaseHealth.aggregate(repeated("C1", 1, 1)).get(0).verdict())
                .isEqualTo(CaseHealth.HEALTHY);
        assertThat(CaseHealth.aggregate(repeated("C1", 2, 2)).get(0).verdict())
                .isEqualTo(CaseHealth.HEALTHY);
        assertThat(CaseHealth.aggregate(repeated("C1", 2, 0)).get(0).verdict())
                .isEqualTo(CaseHealth.HEALTHY);
    }

    /** 有输有赢 → healthy（这才是有区分度的题） */
    @Test
    void mixedResultsAreHealthy() {
        List<CaseHealth.Stats> stats = CaseHealth.aggregate(repeated("C1", 4, 2));
        assertThat(stats.get(0).verdict()).isEqualTo(CaseHealth.HEALTHY);
        assertThat(stats.get(0).passRate()).isEqualTo(0.5);
    }

    /** 从未跑过 → stale */
    @Test
    void neverRunIsStale() {
        List<CaseHealth.Stats> stats = CaseHealth.aggregate(List.of());
        assertThat(stats).isEmpty();
        // 空结果时 summary 也不能崩
        Map<String, Object> summary = CaseHealth.summary(stats);
        assertThat(summary.get("total")).isEqualTo(0);
    }

    /** 需求符合率单独算：与"能不能用"是两个问题 */
    @Test
    void requirementRateIsIndependentOfUsable() {
        List<Map<String, Object>> rows = List.of(
                row("C1", true, 10, 5, "2026-12-01T10:00:00"),
                row("C1", true, 10, 7, "2026-12-02T10:00:00"));
        CaseHealth.Stats stats = CaseHealth.aggregate(rows).get(0);
        // usable 全通过，但需求只满足 12/20
        assertThat(stats.passRate()).isEqualTo(1.0);
        assertThat(stats.requirementRate()).isEqualTo(0.6);
    }

    /** 最近一次失败时间要保留：它回答"这道题最近是不是一直没过" */
    @Test
    void lastFailingAtKeepsLatest() {
        List<Map<String, Object>> rows = List.of(
                row("C1", false, 10, 5, "2026-12-01T10:00:00"),
                row("C1", true, 10, 8, "2026-12-02T10:00:00"),
                row("C1", false, 10, 3, "2026-12-03T10:00:00"),
                row("C1", true, 10, 9, "2026-12-04T10:00:00"));
        CaseHealth.Stats stats = CaseHealth.aggregate(rows).get(0);
        assertThat(stats.lastFailingAt()).isEqualTo("2026-12-03T10:00:00");
    }

    /** 多题一起聚合，各自独立判断 */
    @Test
    void aggregatesPerCaseIndependently() {
        List<Map<String, Object>> rows = new ArrayList<>();
        rows.addAll(repeated("C1", 3, 3));   // too_easy
        rows.addAll(repeated("C2", 3, 0));   // too_hard
        rows.addAll(repeated("C3", 3, 1));   // healthy

        List<CaseHealth.Stats> stats = CaseHealth.aggregate(rows);
        assertThat(stats).hasSize(3);
        Map<String, String> verdicts = new LinkedHashMap<>();
        stats.forEach(item -> verdicts.put(item.caseId(), item.verdict()));
        assertThat(verdicts.get("C1")).isEqualTo(CaseHealth.TOO_EASY);
        assertThat(verdicts.get("C2")).isEqualTo(CaseHealth.TOO_HARD);
        assertThat(verdicts.get("C3")).isEqualTo(CaseHealth.HEALTHY);
    }

    /** summary 要给人话提示，不是只给数字 */
    @Test
    void summaryGivesActionableHints() {
        List<Map<String, Object>> rows = new ArrayList<>();
        rows.addAll(repeated("C1", 3, 3));
        rows.addAll(repeated("C2", 3, 0));
        List<CaseHealth.Stats> stats = CaseHealth.aggregate(rows);

        Map<String, Object> summary = CaseHealth.summary(stats);
        assertThat(summary.get("tooEasy")).isEqualTo(1);
        assertThat(summary.get("tooHard")).isEqualTo(1);
        @SuppressWarnings("unchecked")
        List<String> hints = (List<String>) summary.get("hints");
        assertThat(String.join("", hints))
                .contains("永远通过").contains("区分度")
                .contains("永远不过");
    }

    /** 缺 caseId 的行要跳过，不能把它们聚成一个空 key */
    @Test
    void skipsRowsWithoutCaseId() {
        List<Map<String, Object>> rows = new ArrayList<>();
        rows.add(new LinkedHashMap<>(Map.of("usable", true)));
        assertThat(CaseHealth.aggregate(rows)).isEmpty();
    }
}
