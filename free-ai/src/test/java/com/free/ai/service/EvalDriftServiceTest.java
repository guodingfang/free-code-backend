package com.free.ai.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.model.document.AiEvalRun;
import com.free.ai.model.dto.EvalRunPublishDTO;
import com.free.ai.repository.AiEvalRunRepository;
import com.free.ai.service.impl.EvalDriftServiceImpl;
import com.free.ai.support.AiJson;
import com.free.common.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class EvalDriftServiceTest {

    @TempDir
    Path temp;

    private final AiJson aiJson = new AiJson();
    private final AiEvalRunRepository repository = mock(AiEvalRunRepository.class);
    private final Map<String, AiEvalRun> store = new HashMap<>();

    /** 用内存 Map 冒充 Mongo：publish 之后同一进程里能读到 */
    private EvalDriftService service() {
        when(repository.findByRunId(anyString()))
                .thenAnswer(inv -> Optional.ofNullable(store.get(inv.<String>getArgument(0))));
        when(repository.save(any(AiEvalRun.class))).thenAnswer(inv -> {
            AiEvalRun run = inv.getArgument(0);
            store.put(run.getRunId(), run);
            return run;
        });
        when(repository.findTop200ByOrderByGeneratedAtDesc()).thenAnswer(inv -> store.values().stream()
                .sorted(Comparator.comparing(AiEvalRun::getGeneratedAt,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .toList());
        // 告警服务用 ObjectProvider 延迟取：这里给个"没有告警 Bean"的 provider，
        // 验证发布路径在告警缺席时也不会失败（这是它真实的部署形态之一）
        ObjectProvider<EvalAlertService> alertProvider = mock(ObjectProvider.class);
        when(alertProvider.getIfAvailable()).thenReturn(null);
        return new EvalDriftServiceImpl(aiJson, repository, alertProvider, temp.toString());
    }

    @Test
    void readsRunsLatestTrendAndDetail() throws Exception {
        Path run1 = temp.resolve("2026-11-10");
        Path run2 = temp.resolve("2026-11-11");
        writeRun(run1, 1, 1, 0, 0.1);
        writeRun(run2, 1, 1, 1, 0.4);

        EvalDriftService service = service();

        List<Map<String, Object>> runs = service.runs(20);
        assertThat(runs).hasSize(2);
        assertThat(runs.get(0).get("runId")).isEqualTo("2026-11-11");
        assertThat(runs.get(0).get("breaking")).isEqualTo(1);
        assertThat(runs.get(0).get("source")).isEqualTo("files");

        Map<String, Object> latest = service.latest();
        assertThat(latest).isNotNull();
        assertThat(latest.get("runId")).isEqualTo("2026-11-11");
        assertThat(latest.get("schemaPassed")).isEqualTo(1);
        assertThat(latest.get("cases")).isNotNull();

        List<Map<String, Object>> trend = service.trend(20);
        assertThat(trend).hasSize(2);
        assertThat(trend.get(0).get("runId")).isEqualTo("2026-11-10");
        assertThat(trend.get(1).get("runId")).isEqualTo("2026-11-11");

        Map<String, Object> detail = service.detail("2026-11-11", "P2-G01");
        assertThat(detail).isNotNull();
        assertThat(detail.get("driftScore")).isEqualTo(0.4);
        assertThat(detail.get("runId")).isEqualTo("2026-11-11");
        assertThat(detail.get("caseId")).isEqualTo("P2-G01");
    }

    @Test
    void rejectsPathTraversalAndMissingData() {
        EvalDriftService service = service();
        assertThat(service.latest()).isNull();
        assertThat(service.runs(20)).isEmpty();
        assertThat(service.detail("../x", "P2-G01")).isNull();
        assertThat(service.detail("2026-11-11", "../../x")).isNull();

        Map<String, Object> status = service.status();
        assertThat(status.get("exists")).isEqualTo(true);
        assertThat(status.get("readable")).isEqualTo(true);
        assertThat(status.get("runCount")).isEqualTo(0);
        assertThat(status.get("source")).isEqualTo("none");
        assertThat(status.get("latestRunId")).isNull();
        // 空态提示里带的命令必须指向**现行**执行器。
        // 原来这里断言 live-gate.mjs，但那个脚本已删除（评测执行器迁到 scripts/eval 并换了实现），
        // 断言旧路径等于把"教人执行一条跑不通的命令"锁进测试里。
        assertThat((String) status.get("hint")).contains("run-p2-generation-eval.mjs");
        // 命令同时以结构化字段给出，前端不必再硬编码（hint 只说明空态原因）
        assertThat(status.get("runCommand")).isEqualTo("node scripts/eval/run-p2-generation-eval.mjs");
    }

    @Test
    void statusReportsIgnoredDirectoriesAndLatestRun() throws Exception {
        writeRun(temp.resolve("2026-11-11"), 1, 1, 0, 0.1);
        // 只有一个空的 schemas 目录：没有任何结果文件，算不出 run
        Files.createDirectories(temp.resolve("2026-11-10").resolve("schemas"));
        Files.writeString(temp.resolve("2026-11-10").resolve("schemas").resolve("P2-G01.json"), "{}");

        EvalDriftService service = service();
        Map<String, Object> status = service.status();
        assertThat(status.get("runCount")).isEqualTo(1);
        assertThat(status.get("ignoredCount")).isEqualTo(1);
        assertThat(status.get("diskRunCount")).isEqualTo(1);
        assertThat(status.get("mongoRunCount")).isEqualTo(0);
        assertThat(status.get("latestRunId")).isEqualTo("2026-11-11");
        assertThat(status.get("hint")).isNull();
    }

    @Test
    void runWithoutDriftSummaryIsStillVisible() throws Exception {
        // 旧版 gate 没配基线时不产 drift-summary.json，只有结构结果
        Path dir = temp.resolve("2026-11-09");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("schema-results.json"),
                "{\"generatedAt\":\"2026-11-09T01:00:00Z\",\"total\":11,\"passed\":9}");
        Files.writeString(dir.resolve("apply-summary.json"), "{\"total\":11,\"passed\":10}");

        EvalDriftService service = service();
        Map<String, Object> run = service.run("2026-11-09");

        assertThat(run).isNotNull();
        assertThat(run.get("driftMissing")).isEqualTo(true);
        assertThat(run.get("schemaTotal")).isEqualTo(11);
        assertThat(run.get("schemaRate")).isEqualTo(0.818);
        assertThat(run.get("applyRate")).isEqualTo(0.909);
        assertThat(run.get("breaking")).isEqualTo(0);
        assertThat(service.latest().get("runId")).isEqualTo("2026-11-09");
    }

    @Test
    void publishedRunIsReadableWithoutAnyDiskDirectory() {
        EvalDriftService service = service();
        Map<String, Object> published = service.publish(dto("2026-11-17-144043", 0.1), 1L, "live-gate");

        assertThat(published.get("runId")).isEqualTo("2026-11-17-144043");
        assertThat(published.get("source")).isEqualTo("mongo");
        assertThat(published.get("schemaRate")).isEqualTo(1.0);
        assertThat(published.get("applyRate")).isEqualTo(1.0);
        assertThat(published.get("gatePassed")).isEqualTo(true);
        assertThat(published.get("totalCases")).isEqualTo(2);

        Map<String, Object> latest = service.latest();
        assertThat(latest).isNotNull();
        assertThat(latest.get("runId")).isEqualTo("2026-11-17-144043");

        Map<String, Object> status = service.status();
        assertThat(status.get("source")).isEqualTo("mongo");
        assertThat(status.get("mongoRunCount")).isEqualTo(1);
        assertThat(status.get("runCount")).isEqualTo(1);
        assertThat(status.get("hint")).isNull();

        Map<String, Object> detail = service.detail("2026-11-17-144043", "P2-G01");
        assertThat(detail).isNotNull();
        assertThat(detail.get("driftScore")).isEqualTo(0.1);
        assertThat((List<?>) detail.get("warnings")).isNotEmpty();
        assertThat((List<?>) detail.get("breaking")).isEmpty();
    }

    @Test
    void publishIsIdempotentPerRunId() {
        EvalDriftService service = service();
        service.publish(dto("2026-11-17-144043", 0.1), 1L, "live-gate");
        service.publish(dto("2026-11-17-144043", 0.2), 2L, "admin");

        assertThat(store).hasSize(1);
        AiEvalRun stored = store.get("2026-11-17-144043");
        assertThat(stored.getPublishedBy()).isEqualTo("admin");
        assertThat(stored.getPayloadJson()).contains("0.2");
        assertThat(stored.getGeneratedAt()).isNotNull();
    }

    @Test
    void mongoRunWinsOverDiskRunWithSameId() throws Exception {
        writeRun(temp.resolve("2026-11-11"), 1, 1, 3, 0.5);
        EvalDriftService service = service();
        service.publish(dto("2026-11-11", 0.1), 1L, "live-gate");

        Map<String, Object> run = service.run("2026-11-11");
        assertThat(run).isNotNull();
        assertThat(run.get("source")).isEqualTo("mongo");
        assertThat(run.get("breaking")).isEqualTo(0);

        Map<String, Object> status = service.status();
        assertThat(status.get("source")).isEqualTo("mongo+files");
        assertThat(status.get("runCount")).isEqualTo(1);
    }

    @Test
    void mongoRunBecomesLatestEvenWhenDiskHasOlderRuns() throws Exception {
        writeRun(temp.resolve("2026-11-11"), 1, 1, 0, 0.1);
        EvalDriftService service = service();
        service.publish(dto("2026-11-17-144043", 0.1), 1L, "live-gate");

        assertThat(service.latest().get("runId")).isEqualTo("2026-11-17-144043");
        assertThat(service.runs(20)).hasSize(2);
    }

    @Test
    void publishRejectsUnsafeRunIdAndEmptyPayload() {
        EvalDriftService service = service();

        EvalRunPublishDTO unsafe = dto("../escape", 0.1);
        assertThatThrownBy(() -> service.publish(unsafe, 1L, "live-gate"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("runId");

        EvalRunPublishDTO empty = new EvalRunPublishDTO();
        empty.setRunId("2026-11-17-144043");
        assertThatThrownBy(() -> service.publish(empty, 1L, "live-gate"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("schema");
    }

    // ------------------------------------------------------------------ fixtures

    private EvalRunPublishDTO dto(String runId, double driftScore) {
        EvalRunPublishDTO dto = new EvalRunPublishDTO();
        dto.setRunId(runId);
        dto.setGeneratedAt("2026-11-17T06:40:43Z");
        dto.setSchema(json("{\"total\":2,\"passed\":2}"));
        dto.setApply(json("{\"total\":2,\"passed\":2}"));
        dto.setGate(json("{\"passed\":true}"));
        dto.setDrift(json("""
                {"generatedAt":"2026-11-17T06:40:43Z","threshold":0.35,"total":2,"stable":2,
                 "breaking":0,"knownBreaking":0,"warningCases":1,
                 "cases":[
                   {"caseId":"P2-G01","driftScore":%f,"breaking":0,"warnings":1,"stable":true},
                   {"caseId":"P2-G02","driftScore":0.08,"breaking":0,"warnings":0,"stable":true}
                 ]}
                """.formatted(driftScore)));
        dto.setCases(Map.of("P2-G01", json("""
                {"driftScore":%f,"stable":true,
                 "breaking":[],
                 "warnings":[{"kind":"TYPE_ADDED","detail":"新增组件类型：TablePro","severity":"warning"}],
                 "info":[]}
                """.formatted(driftScore))));
        return dto;
    }

    private JsonNode json(String raw) {
        return aiJson.tryRead(raw);
    }

    private void writeRun(Path dir, int schemaPassed, int schemaTotal,
                          int breaking, double driftScore) throws Exception {
        Files.createDirectories(dir.resolve("drift"));
        Files.writeString(dir.resolve("drift-summary.json"), """
                {
                  "generatedAt": "2026-11-11T00:00:00Z",
                  "total": 1,
                  "stable": 1,
                  "breaking": %d,
                  "knownBreaking": 0,
                  "warningCases": 0,
                  "cases": [
                    {"caseId": "P2-G01", "driftScore": %.1f, "breaking": %d, "warnings": 0, "stable": true}
                  ]
                }
                """.formatted(breaking, driftScore, breaking));
        Files.writeString(dir.resolve("schema-results.json"), """
                {"total": %d, "passed": %d}
                """.formatted(schemaTotal, schemaPassed));
        Files.writeString(dir.resolve("apply-summary.json"), """
                {"total": 1, "passed": 1}
                """);
        Files.writeString(dir.resolve("gate-report.json"), """
                {"passed": true}
                """);
        Files.writeString(dir.resolve("drift").resolve("P2-G01.json"), """
                {"driftScore": %.1f, "stable": true,
                 "breaking": [], "warnings": [{"kind": "TYPE_ADDED", "detail": "x"}], "info": []}
                """.formatted(driftScore));
    }
}
