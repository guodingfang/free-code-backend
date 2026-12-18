package com.free.eval.service;

import com.free.eval.model.document.AiEvalRun;
import com.free.eval.repository.AiEvalCaseResultRepository;
import com.free.eval.repository.AiEvalCaseSetRepository;
import com.free.eval.repository.AiEvalRunRepository;
import com.free.eval.service.impl.EvalRegressionServiceImpl;
import com.free.eval.support.EvalJson;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 两臂对照：这是整个闭环里唯一算"因果"的地方。
 * <p>
 * 三条边界必须锁死：
 * <ol>
 *   <li>只比两次<b>都测过</b>的用例 —— 缺席不等于不可用（历史误报的根因）；</li>
 *   <li>有退步就判 worse，不看净胜 —— 一条错规则会跟随之后每一次生成；</li>
 *   <li>需求符合率按<b>断言条数</b>聚合，不按用例平均。</li>
 * </ol>
 */
class EvalRegressionCompareTest {

    private final AiEvalRunRepository repository = mock(AiEvalRunRepository.class);
    private final AiEvalCaseResultRepository caseResultRepository =
            mock(AiEvalCaseResultRepository.class);
    private final AiEvalCaseSetRepository caseSetRepository = mock(AiEvalCaseSetRepository.class);
    private final EvalRegressionServiceImpl service =
            new EvalRegressionServiceImpl(repository, new EvalJson(),
                    caseResultRepository, caseSetRepository);

    private AiEvalRun run(String runId, String lessonMode, String casesJson) {
        AiEvalRun run = new AiEvalRun();
        run.setRunId(runId);
        run.setGeneratedAt(LocalDateTime.now());
        run.setPayloadJson("{\"schema\":{\"metricVersion\":4,\"lessonMode\":\"" + lessonMode
                + "\",\"cases\":" + casesJson + "}}");
        return run;
    }

    private void given(AiEvalRun... runs) {
        for (AiEvalRun run : runs) {
            when(repository.findByRunId(run.getRunId())).thenReturn(Optional.of(run));
        }
    }

    private String caseJson(String id, boolean usable, int reqTotal, int reqPassed) {
        return "{\"id\":\"" + id + "\",\"usable\":" + usable
                + ",\"requirementChecks\":{\"total\":" + reqTotal + ",\"passed\":" + reqPassed + "}}";
    }

    @Test
    void fixesAreDetected() {
        given(run("off", "off", "[" + caseJson("G03", false, 5, 3) + "," + caseJson("G05", true, 4, 4) + "]"),
                run("on", "auto", "[" + caseJson("G03", true, 5, 5) + "," + caseJson("G05", true, 4, 4) + "]"));

        Map<String, Object> result = service.compare("off", "on");

        assertThat(result.get("comparable")).isEqualTo(true);
        assertThat(result.get("fixed")).isEqualTo(java.util.List.of("G03"));
        assertThat(result.get("regressed")).isEqualTo(java.util.List.of());
        assertThat(result.get("verdict")).isEqualTo("effective");
        assertThat(result.get("baselineLessonMode")).isEqualTo("off");
        assertThat(result.get("candidateLessonMode")).isEqualTo("auto");
    }

    /** 有退步就判 worse：哪怕同时修好更多条，也不要引入回退 */
    @Test
    void anyRegressionOutweighsFixes() {
        given(run("off", "off", "[" + caseJson("G03", false, 5, 3) + "," + caseJson("G05", true, 4, 4) + "]"),
                run("on", "auto", "[" + caseJson("G03", true, 5, 5) + "," + caseJson("G05", false, 4, 1) + "]"));

        Map<String, Object> result = service.compare("off", "on");

        assertThat(result.get("fixed")).isEqualTo(java.util.List.of("G03"));
        assertThat(result.get("regressed")).isEqualTo(java.util.List.of("G05"));
        assertThat(result.get("verdict")).isEqualTo("worse");
    }

    /** 只有两臂都测过的用例参与比较：缺席 ≠ 不可用 */
    @Test
    void onlyComparesCasesMeasuredInBothRuns() {
        given(run("off", "off", "[" + caseJson("G03", true, 5, 5) + "," + caseJson("G04", true, 3, 3) + "]"),
                run("on", "auto", "[" + caseJson("G03", true, 5, 5) + "]"));

        Map<String, Object> result = service.compare("off", "on");

        assertThat(result.get("comparableCases")).isEqualTo(1);
        // G04 这次没测，不能被当成"退步"
        assertThat(result.get("regressed")).isEqualTo(java.util.List.of());
    }

    @Test
    void requirementRateAggregatesByCheckCount() {
        given(run("off", "off", "[" + caseJson("A", true, 10, 5) + "," + caseJson("B", true, 2, 2) + "]"),
                run("on", "auto", "[" + caseJson("A", true, 10, 9) + "," + caseJson("B", true, 2, 2) + "]"));

        Map<String, Object> result = service.compare("off", "on");

        // 基线 7/12，候选 11/12；口径与 usableRate 一致，保留 3 位小数
        assertThat(result.get("baselineRequirementRate")).isEqualTo(0.583);
        assertThat(result.get("candidateRequirementRate")).isEqualTo(0.917);
        assertThat(result.get("requirementDelta")).isEqualTo(0.333);
    }

    @Test
    void missingRunIsNotComparable() {
        given(run("off", "off", "[" + caseJson("G03", true, 1, 1) + "]"));
        when(repository.findByRunId("nope")).thenReturn(Optional.empty());

        Map<String, Object> result = service.compare("off", "nope");

        assertThat(result.get("comparable")).isEqualTo(false);
        assertThat(result.get("note")).asString().contains("候选 run 不存在");
    }

    @Test
    void noCommonCasesIsNotComparable() {
        given(run("off", "off", "[" + caseJson("G03", true, 1, 1) + "]"),
                run("on", "auto", "[" + caseJson("G04", true, 1, 1) + "]"));

        Map<String, Object> result = service.compare("off", "on");

        assertThat(result.get("comparable")).isEqualTo(false);
        assertThat(result.get("note")).asString().contains("没有共同测过");
    }

    @Test
    void noChangeIsNoEffect() {
        given(run("off", "off", "[" + caseJson("G03", true, 5, 5) + "]"),
                run("on", "auto", "[" + caseJson("G03", true, 5, 5) + "]"));

        assertThat(service.compare("off", "on").get("verdict")).isEqualTo("no_effect");
    }
}
