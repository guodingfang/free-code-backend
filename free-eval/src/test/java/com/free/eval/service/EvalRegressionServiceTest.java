package com.free.eval.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.eval.model.document.AiEvalRun;
import com.free.eval.repository.AiEvalCaseResultRepository;
import com.free.eval.repository.AiEvalCaseSetRepository;
import com.free.eval.repository.AiEvalRunRepository;
import com.free.eval.service.impl.EvalRegressionServiceImpl;
import com.free.eval.support.EvalJson;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 可用率回归。
 * <p>
 * 最容易做错的一点：**旧 run 没有 {@code usable} 字段**（那时只有「业务断言全过」的 passed）。
 * 若把缺失当成 0，趋势图上会出现断崖式假下跌，而且会误报"整体退步"。
 * 这里锁住：缺失 → usableRate 为 null；相邻两次口径不同 → delta 为 null 且标记 crossMetricVersion。
 */
class EvalRegressionServiceTest {

    private final AiEvalRunRepository repository = mock(AiEvalRunRepository.class);
    private final AiEvalCaseResultRepository caseResultRepository =
            mock(AiEvalCaseResultRepository.class);
    private final AiEvalCaseSetRepository caseSetRepository = mock(AiEvalCaseSetRepository.class);
    private final ObjectMapper mapper = new ObjectMapper();
    private final EvalRegressionServiceImpl service =
            new EvalRegressionServiceImpl(repository, new EvalJson(),
                    caseResultRepository, caseSetRepository);

    /** 构造一次 run 的 payload；usable 传 null 表示旧口径（没有该字段） */
    private AiEvalRun run(String runId, String at, Integer usable, int total, List<String> usableIds) {
        return run(runId, at, usable, total, usableIds, List.of());
    }

    /**
     * 带「测了但不可用」的用例。
     * <p>
     * ⚠️ 必须显式给：cases 里没有某条用例表示**这次没测它**，而不是"它不可用"。
     * 两者会得出完全不同的退步结论 —— 早期把"缺席"当成"不可用"，
     * 结果跑一条调试用例就让看板标红。
     */
    private AiEvalRun run(String runId, String at, Integer usable, int total,
                          List<String> usableIds, List<String> unusableIds) {
        StringBuilder cases = new StringBuilder();
        for (String id : usableIds) {
            if (cases.length() > 0) {
                cases.append(',');
            }
            cases.append("{\"id\":\"").append(id).append("\",\"usable\":true}");
        }
        for (String id : unusableIds) {
            if (cases.length() > 0) {
                cases.append(',');
            }
            cases.append("{\"id\":\"").append(id).append("\",\"usable\":false}");
        }
        String schema = "{\"total\":" + total + ","
                + "\"passed\":" + total + ","
                + (usable == null ? "" : "\"usable\":" + usable + ",\"metricVersion\":2,")
                + "\"cases\":[" + cases + "]}";
        AiEvalRun row = new AiEvalRun();
        row.setRunId(runId);
        row.setGeneratedAt(LocalDateTime.parse(at));
        row.setPayloadJson("{\"runId\":\"" + runId + "\",\"schema\":" + schema + "}");
        return row;
    }

    private void given(List<AiEvalRun> rows) {
        when(repository.findTop200ByOrderByGeneratedAtDesc()).thenReturn(rows);
    }

    @Test
    void reportsRegressionBetweenTwoNewStyleRuns() {
        given(List.of(
                run("r2", "2026-11-24T10:00:00", 9, 11, List.of("G02", "G03", "G04"), List.of("G05")),
                run("r1", "2026-11-24T09:00:00", 11, 11, List.of("G02", "G03", "G04", "G05"))));

        Map<String, Object> result = service.latest(10);

        @SuppressWarnings("unchecked")
        Map<String, Object> latest = (Map<String, Object>) result.get("latest");
        assertThat(latest.get("runId")).isEqualTo("r2");
        assertThat(latest.get("usableRate")).isEqualTo(0.818);
        assertThat(result.get("crossMetricVersion")).isEqualTo(false);
        // r1 里可用的 G05 在 r2 里不可用了
        assertThat(result.get("regressed")).isEqualTo(List.of("G05"));
        assertThat(result.get("delta")).isEqualTo(-0.182);
    }

    /** 旧 run 没有 usable 字段：不能当 0，否则会画出假下跌 */
    @Test
    void legacyRunHasNullRateNotZero() {
        given(List.of(run("old", "2026-11-23T10:00:00", null, 11, List.of())));

        Map<String, Object> result = service.latest(10);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> points = (List<Map<String, Object>>) result.get("points");
        assertThat(points).hasSize(1);
        assertThat(points.get(0).get("usable")).isNull();
        assertThat(points.get(0).get("usableRate")).isNull();
        assertThat(points.get(0).get("metricVersion")).isEqualTo(1);
    }

    /** 两次都没有可用率（都是旧口径）时 delta 必须是 null，不能是 0 */
    @Test
    void nullRatesYieldNullDeltaNotZero() {
        given(List.of(
                run("r2", "2026-11-24T10:00:00", null, 11, List.of()),
                run("r1", "2026-11-24T09:00:00", null, 11, List.of())));

        Map<String, Object> result = service.latest(10);

        assertThat(result.get("delta")).isNull();
        assertThat(result.get("note")).asString().contains("无法比较");
    }

    /** 口径变了就不能算 delta：比率不可比 */
    @Test
    void crossMetricVersionSuppressesDelta() {
        given(List.of(
                run("r2", "2026-11-24T10:00:00", 9, 11, List.of("G02")),
                run("old", "2026-11-23T10:00:00", null, 11, List.of())));

        Map<String, Object> result = service.latest(10);

        assertThat(result.get("crossMetricVersion")).isEqualTo(true);
        assertThat(result.get("delta")).isNull();
        assertThat(result.get("regressed")).isEqualTo(List.of());
    }

    @Test
    void firstRunHasNoDelta() {
        given(List.of(run("r1", "2026-11-24T09:00:00", 11, 11, List.of("G02"))));

        Map<String, Object> result = service.latest(10);

        assertThat(result.get("previous")).isNull();
        assertThat(result.get("delta")).isNull();
    }

    @Test
    void emptyWhenNoRuns() {
        given(List.of());

        Map<String, Object> result = service.latest(10);

        assertThat(result.get("points")).isEqualTo(List.of());
        assertThat(result.get("latest")).isNull();
    }

    @Test
    void casesDetailExposesUsableAndObservations() {
        AiEvalRun row = new AiEvalRun();
        row.setRunId("r1");
        row.setGeneratedAt(LocalDateTime.now());
        row.setPayloadJson("{\"schema\":{\"total\":1,\"passed\":1,\"usable\":1,\"cases\":["
                + "{\"id\":\"P2-G01\",\"usable\":true,\"schemaValid\":true,"
                + "\"observations\":[\"minSelectOptions\"],\"failed\":[],\"renderStatus\":\"passed\"}]}}");
        when(repository.findByRunId(anyString())).thenReturn(Optional.of(row));

        List<Map<String, Object>> rows = service.cases("r1");

        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("id")).isEqualTo("P2-G01");
        assertThat(rows.get(0).get("usable")).isEqualTo(true);
        assertThat(rows.get(0).get("observations")).isEqualTo(List.of("minSelectOptions"));
        assertThat(rows.get(0).get("renderStatus")).isEqualTo("passed");
    }

    /** 点数按时间正序，前端可直接画线 */
    @Test
    void pointsAreChronological() {
        List<AiEvalRun> rows = new ArrayList<>();
        rows.add(run("r3", "2026-11-24T12:00:00", 10, 11, List.of("G02")));
        rows.add(run("r1", "2026-11-24T09:00:00", 9, 11, List.of("G02")));
        rows.add(run("r2", "2026-11-24T10:00:00", 11, 11, List.of("G02")));
        given(rows);

        Map<String, Object> result = service.latest(10);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> points = (List<Map<String, Object>>) result.get("points");
        assertThat(points).extracting((point) -> point.get("runId"))
                .containsExactly("r1", "r2", "r3");
    }
}
