package com.free.eval.service;

import com.free.eval.model.document.AiEvalCaseResult;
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
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 评测页可读性：题名/题面、失败原因翻译、生成失败与页面质量区分。
 */
class EvalReadabilityTest {

    private final AiEvalRunRepository runRepository = mock(AiEvalRunRepository.class);
    private final AiEvalCaseResultRepository caseResultRepository =
            mock(AiEvalCaseResultRepository.class);
    private final AiEvalCaseSetRepository caseSetRepository = mock(AiEvalCaseSetRepository.class);
    private final EvalRegressionServiceImpl service = new EvalRegressionServiceImpl(
            runRepository, new EvalJson(), caseResultRepository, caseSetRepository);

    private AiEvalRun run(String runId, String schemaJson) {
        AiEvalRun run = new AiEvalRun();
        run.setRunId(runId);
        run.setGeneratedAt(LocalDateTime.parse("2026-12-18T10:00:00"));
        run.setPayloadJson("{\"runId\":\"" + runId + "\",\"schema\":" + schemaJson + "}");
        when(runRepository.findByRunId(runId)).thenReturn(Optional.of(run));
        return run;
    }

    @Test
    void latestSplitsGenerationFailuresFromPageQuality() {
        String schema = """
                {"total":4,"passed":2,"usable":2,"usableBase":4,"metricVersion":4,
                 "caseSetVersion":"v3","caseSetName":"基础页",
                 "cases":[
                   {"id":"C-1","name":"E1 基数管理","usable":true,"schemaValid":true,
                    "failed":[],"failedHardChecks":[],"renderStatus":"not_run"},
                   {"id":"C-2","name":"E2 交易单元","usable":false,"schemaValid":true,
                    "failed":["validated"],"failedHardChecks":["validated"],"renderStatus":"not_run"},
                   {"id":"C-3","name":"E3 私有数据","usable":false,"schemaValid":false,
                    "failed":["sse"],"failedHardChecks":["sse"],"renderStatus":"not_run"},
                   {"id":"C-4","name":"E4 结算报表","usable":false,"schemaValid":false,
                    "failed":["parseOk"],"failedHardChecks":["parseOk"],"renderStatus":"not_run"}
                 ]}
                """;
        AiEvalRun run = run("r4", schema);
        when(runRepository.findTop200ByOrderByGeneratedAtDesc()).thenReturn(List.of(run));

        Map<String, Object> result = service.latest(10);

        @SuppressWarnings("unchecked")
        Map<String, Object> outcomes = (Map<String, Object>) result.get("outcomes");
        assertThat(outcomes.get("generationFailed")).isEqualTo(2);
        assertThat(outcomes.get("parseFailed")).isEqualTo(1);
        assertThat(outcomes.get("structureFailed")).isEqualTo(1);
        assertThat(outcomes.get("dataFailed")).isEqualTo(0);
        assertThat(outcomes.get("applyFailed")).isEqualTo(0);
        assertThat(outcomes.get("evaluableCases")).isEqualTo(2);
        assertThat(outcomes.get("usable")).isEqualTo(2);
        assertThat(result.get("evaluableUsableRate")).isEqualTo(1.0);
        assertThat(result.get("caseSetVersion")).isEqualTo("v3");
        assertThat(result.get("caseSetName")).isEqualTo("基础页");

        @SuppressWarnings("unchecked")
        Map<String, Object> latest = (Map<String, Object>) result.get("latest");
        assertThat(latest.get("caseSetVersion")).isEqualTo("v3");
        @SuppressWarnings("unchecked")
        Map<String, Object> latestOutcomes = (Map<String, Object>) latest.get("outcomes");
        assertThat(latestOutcomes.get("generationFailed")).isEqualTo(2);
    }

    @Test
    void casesCarryNamesPromptsAndTranslatedFailureDetails() {
        String schema = """
                {"total":2,"passed":1,"usable":1,"usableBase":2,"metricVersion":4,
                 "caseSetVersion":"v3",
                 "cases":[
                   {"id":"C-1","name":"E1 基数管理","casePrompt":"做一个「基数管理」页面",
                    "category":"基础页","caseSetVersion":"v3","usable":true,"schemaValid":true,
                    "failed":[],"failedHardChecks":[],"renderStatus":"not_run",
                    "requirementChecks":{"total":3,"passed":2}},
                   {"id":"C-2","name":"E2 交易单元","casePrompt":"做一个「交易单元信息」页面",
                    "category":"基础页","caseSetVersion":"v3","usable":false,"schemaValid":true,
                    "failed":["validated","errors"],"failedHardChecks":["validated","errors"],
                    "renderStatus":"not_run"}
                 ]}
                """;
        run("r-cases", schema);

        List<Map<String, Object>> rows = service.cases("r-cases");

        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).get("caseName")).isEqualTo("E1 基数管理");
        assertThat(rows.get(0).get("casePrompt")).isEqualTo("做一个「基数管理」页面");
        assertThat(rows.get(0).get("category")).isEqualTo("基础页");
        assertThat(rows.get(0).get("caseSetVersion")).isEqualTo("v3");
        @SuppressWarnings("unchecked")
        Map<String, Object> requirement = (Map<String, Object>) rows.get(0).get("requirementChecks");
        assertThat(requirement.get("total")).isEqualTo(3);
        assertThat(requirement.get("passed")).isEqualTo(2);

        assertThat(rows.get(1).get("failedHardChecks"))
                .isEqualTo(List.of("validated", "errors"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> details =
                (List<Map<String, Object>>) rows.get(1).get("hardFailureDetails");
        assertThat(details).hasSize(2);
        assertThat(details.get(0).get("code")).isEqualTo("validated");
        assertThat(details.get(0).get("label")).isEqualTo("结构校验未通过");
        assertThat(details.get(0).get("category")).isEqualTo("structure");
        assertThat(details.get(1).get("label")).isEqualTo("存在校验错误");
    }

    @Test
    void legacyRunFallsBackToStoredCaseSnapshotNotCurrentBank() {
        String schema = """
                {"total":1,"usable":1,"usableBase":1,"metricVersion":4,
                 "cases":[
                   {"id":"C-OLD","usable":true,"schemaValid":true,
                    "failed":[],"failedHardChecks":[],"renderStatus":"not_run"},
                   {"id":"C-ANNON","usable":true,"schemaValid":true,
                    "failed":[],"failedHardChecks":[],"renderStatus":"not_run"}
                 ]}
                """;
        run("old-run", schema);
        AiEvalCaseResult snapshot = new AiEvalCaseResult();
        snapshot.setRunId("old-run");
        snapshot.setCaseId("C-OLD");
        snapshot.setCaseName("旧题快照名");
        snapshot.setSetVersion("v1");
        when(caseResultRepository.findByRunId("old-run")).thenReturn(List.of(snapshot));
        when(caseSetRepository.findByVersion(anyString())).thenReturn(Optional.empty());
        when(caseSetRepository.findByVersion(any())).thenReturn(Optional.empty());

        List<Map<String, Object>> rows = service.cases("old-run");

        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).get("caseName")).isEqualTo("旧题快照名");
        assertThat(rows.get(0).get("caseSetVersion")).isEqualTo("v1");
        assertThat(rows.get(0).get("casePrompt")).isNull();
        // 既没有快照也没有题面：给「未命名测试题」，不返回空串
        assertThat(rows.get(1).get("caseName")).isEqualTo("未命名测试题");
    }

    @Test
    void compareNamesCasesAndFlagsGenerationRegressions() {
        String baseline = """
                {"total":2,"passed":1,"usable":1,"usableBase":2,"metricVersion":4,"cases":[
                  {"id":"C-1","name":"E1 基数管理","usable":true,"requirementChecks":{"total":1,"passed":1}},
                  {"id":"C-2","name":"E2 交易单元","usable":false,"failedHardChecks":["validated"],
                   "requirementChecks":{"total":1,"passed":0}}
                ]}
                """;
        String candidate = """
                {"total":2,"passed":1,"usable":1,"usableBase":2,"metricVersion":4,"cases":[
                  {"id":"C-1","name":"E1 基数管理","usable":false,
                   "failedHardChecks":["parseOk","schema"],"requirementChecks":{"total":1,"passed":0}},
                  {"id":"C-2","name":"E2 交易单元","usable":true,"requirementChecks":{"total":1,"passed":1}}
                ]}
                """;
        run("off", baseline);
        run("on", candidate);

        Map<String, Object> result = service.compare("off", "on");

        assertThat(result.get("fixed")).isEqualTo(List.of("C-2"));
        assertThat(result.get("regressed")).isEqualTo(List.of("C-1"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> regressedCases =
                (List<Map<String, Object>>) result.get("regressedCases");
        assertThat(regressedCases).hasSize(1);
        assertThat(regressedCases.get(0).get("id")).isEqualTo("C-1");
        assertThat(regressedCases.get(0).get("caseName")).isEqualTo("E1 基数管理");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> fixedCases =
                (List<Map<String, Object>>) result.get("fixedCases");
        assertThat(fixedCases.get(0).get("caseName")).isEqualTo("E2 交易单元");
        assertThat(result.get("generationRegressions")).isEqualTo(List.of("C-1"));
        assertThat(result.get("verdict")).isEqualTo("worse");
        assertThat(result.get("verdictLabel")).isEqualTo("变差");
        assertThat(result.get("verdictReason")).asString()
                .contains("E1 基数管理", "生成阶段失败");
    }
}
