package com.free.eval.service.impl;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 需求符合率的聚合口径：分母是**断言条数**，不是用例数。
 * <p>
 * 为什么这条要单独锁：题库里题目的断言数差别很大（P2-G01 有 15 条，
 * P2-G08 只有 5 条）。如果按用例平均，一条只有 1 个断言的简单题会和 15 条的复杂题同权，
 * 数字会系统性偏乐观 —— 而这种偏差在页面上看不出来，只会让人误以为"质量挺好"。
 */
class RequirementTotalsTest {

    private static Map<String, Object> caseRow(int total, int passed) {
        Map<String, Object> requirement = new LinkedHashMap<>();
        requirement.put("total", total);
        requirement.put("passed", passed);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("requirementChecks", requirement);
        return row;
    }

    @Test
    void sumsAcrossCasesByCheckCount() {
        List<Map<String, Object>> cases = List.of(caseRow(15, 5), caseRow(5, 4));
        int[] totals = EvalExecutorService.requirementTotals(cases);
        assertThat(totals[0]).isEqualTo(20);
        assertThat(totals[1]).isEqualTo(9);
    }

    /** 有空行的用例（判失败但没产出 requirementChecks）不能让分母变小 */
    @Test
    void skipsRowsWithoutRequirementBlock() {
        List<Map<String, Object>> cases = new ArrayList<>();
        cases.add(caseRow(10, 7));
        Map<String, Object> bare = new LinkedHashMap<>();
        bare.put("usable", false);
        cases.add(bare);
        int[] totals = EvalExecutorService.requirementTotals(cases);
        assertThat(totals[0]).isEqualTo(10);
        assertThat(totals[1]).isEqualTo(7);
    }

    @Test
    void returnsZeroWhenNothingMeasured() {
        assertThat(EvalExecutorService.requirementTotals(List.of())).containsExactly(0, 0);
        assertThat(EvalExecutorService.requirementTotals(null)).containsExactly(0, 0);
    }

    /** null 行不能抛；聚合是旁路，不能因为一条脏数据让整轮 run 失败 */
    @Test
    void toleratesNullRow() {
        List<Map<String, Object>> cases = new ArrayList<>();
        cases.add(null);
        cases.add(caseRow(3, 2));
        assertThat(EvalExecutorService.requirementTotals(cases)).containsExactly(3, 2);
    }
}
