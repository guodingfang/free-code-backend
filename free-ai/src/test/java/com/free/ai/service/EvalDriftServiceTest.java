package com.free.ai.service;
import com.free.ai.service.impl.EvalDriftServiceImpl;

import com.free.ai.support.AiJson;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class EvalDriftServiceTest {

    @TempDir
    Path temp;

    @Test
    void readsRunsLatestTrendAndDetail() throws Exception {
        Path run1 = temp.resolve("2026-11-10");
        Path run2 = temp.resolve("2026-11-11");
        writeRun(run1, 1, 1, 0, 0.1);
        writeRun(run2, 1, 1, 1, 0.4);

        EvalDriftService service = new EvalDriftServiceImpl(new AiJson(), temp.toString());

        List<Map<String, Object>> runs = service.runs(20);
        assertThat(runs).hasSize(2);
        assertThat(runs.get(0).get("runId")).isEqualTo("2026-11-11");
        assertThat(runs.get(0).get("breaking")).isEqualTo(1);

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
        EvalDriftService service = new EvalDriftServiceImpl(new AiJson(), temp.toString());
        assertThat(service.latest()).isNull();
        assertThat(service.runs(20)).isEmpty();
        assertThat(service.detail("../x", "P2-G01")).isNull();
        assertThat(service.detail("2026-11-11", "../../x")).isNull();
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
