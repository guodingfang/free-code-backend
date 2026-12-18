package com.free.eval.service;

import com.free.eval.model.document.AiEvalRun;
import com.free.eval.repository.AiEvalCaseResultRepository;
import com.free.eval.repository.AiEvalCaseSetRepository;
import com.free.eval.repository.AiEvalRunRepository;
import com.free.eval.service.impl.EvalRegressionServiceImpl;
import com.free.eval.support.EvalJson;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 退步判定：**只比两次都测过的用例**。
 * <p>
 * 这一条是实测踩出来的：跑一条调试用例（G09），看板立刻标红「1 条用例退步：P2-G07」——
 * 而 G07 那次根本没被测。原因是实现直接拿两个「可用用例集合」做差集，
 * 「上次有、这次没有」被当成了「上次可用、这次不可用」。
 * <p>
 * 为什么必须锁住：这种误报的代价不是"多看一眼"，而是**红色失去意义**。
 * 一旦看板经常误报，人就会开始忽略红色，真正的退化也就没人发现 ——
 * 那比没有看板更糟。
 */
class EvalRegressionPartialComparisonTest {

    private final AiEvalRunRepository runRepository = mock(AiEvalRunRepository.class);
    private final AiEvalCaseResultRepository caseResultRepository =
            mock(AiEvalCaseResultRepository.class);
    private final AiEvalCaseSetRepository caseSetRepository = mock(AiEvalCaseSetRepository.class);

    private EvalRegressionServiceImpl service() {
        return new EvalRegressionServiceImpl(runRepository, new EvalJson(),
                caseResultRepository, caseSetRepository);
    }

    /** 造一条 run：cases 为 [caseId, usable] 对 */
    private AiEvalRun run(String runId, int minute, Object[][] cases) {
        int usableCount = 0;
        StringBuilder json = new StringBuilder();
        for (Object[] item : cases) {
            if (Boolean.TRUE.equals(item[1])) {
                usableCount++;
            }
        }
        // 顶层 usable / usableRate 必须给：缺了它们实现会判定「旧口径 run」而跳过比较，
        // 那测的就不是退步逻辑了（这也是早期真实数据里踩过的坑）。
        json.append("{\"total\":").append(cases.length)
                .append(",\"passed\":").append(cases.length)
                .append(",\"usable\":").append(usableCount)
                .append(",\"usableRate\":").append(cases.length == 0 ? 0d : (double) usableCount / cases.length)
                .append(",\"schemaValid\":").append(cases.length)
                .append(",\"metricVersion\":2,\"cases\":[");
        for (int i = 0; i < cases.length; i++) {
            if (i > 0) {
                json.append(',');
            }
            json.append("{\"id\":\"").append(cases[i][0]).append("\",\"usable\":")
                    .append(cases[i][1]).append(",\"schemaValid\":true,\"failed\":[],\"observations\":[]}");
        }
        json.append("]}");

        AiEvalRun run = new AiEvalRun();
        run.setRunId(runId);
        run.setGeneratedAt(LocalDateTime.of(2026, 11, 26, 10, minute));
        run.setPayloadJson("{\"schema\":" + json + "}");
        return run;
    }

    @Test
    void caseMissingFromLatestRunIsNotRegression() {
        // 上次：G07 可用、G09 可用；这次只测了 G09（仍可用）→ G07 不该被判退步
        AiEvalRun previous = run("run-1", 10, new Object[][]{{"P2-G07", true}, {"P2-G09", true}});
        AiEvalRun latest = run("run-2", 20, new Object[][]{{"P2-G09", true}});
        when(runRepository.findTop200ByOrderByGeneratedAtDesc()).thenReturn(List.of(latest, previous));

        Map<String, Object> result = service().latest(20);

        assertThat(result.get("regressed")).as("未被测到的用例不能算退步").isEqualTo(List.of());
        assertThat(result.get("fixed")).isEqualTo(List.of());
        assertThat(result.get("comparableCases")).isEqualTo(1);
        assertThat(result.get("partialComparison")).isEqualTo(true);
        assertThat(String.valueOf(result.get("note"))).contains("只比较了共同测过的 1 条");
    }

    @Test
    void realRegressionAmongCommonCasesIsReported() {
        // 两次都测了 G07：上次可用、这次不可用 → 真退步，必须报
        AiEvalRun previous = run("run-1", 10, new Object[][]{{"P2-G07", true}, {"P2-G09", true}});
        AiEvalRun latest = run("run-2", 20, new Object[][]{{"P2-G07", false}, {"P2-G09", true}});
        when(runRepository.findTop200ByOrderByGeneratedAtDesc()).thenReturn(List.of(latest, previous));

        Map<String, Object> result = service().latest(20);

        assertThat(result.get("regressed")).isEqualTo(List.of("P2-G07"));
        assertThat(result.get("comparableCases")).isEqualTo(2);
    }

    @Test
    void newlyMeasuredCaseIsNotFixed() {
        // 上次没测 G09、这次测了且可用 → 不能算"修好了"（它只是第一次被验证）
        AiEvalRun previous = run("run-1", 10, new Object[][]{{"P2-G07", true}});
        AiEvalRun latest = run("run-2", 20, new Object[][]{{"P2-G07", true}, {"P2-G09", true}});
        when(runRepository.findTop200ByOrderByGeneratedAtDesc()).thenReturn(List.of(latest, previous));

        Map<String, Object> result = service().latest(20);

        assertThat(result.get("fixed")).as("首次被验证不等于修好了").isEqualTo(List.of());
        assertThat(result.get("regressed")).isEqualTo(List.of());
        assertThat(result.get("comparableCases")).isEqualTo(1);
    }
}
