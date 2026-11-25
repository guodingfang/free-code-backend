package com.free.eval.model.dto;

import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.util.Map;

/**
 * 发布一次 live 评测基线（由 {@code scripts/eval/run-p2-generation-eval.mjs} 跑完自动提交）。
 * <p>
 * 五段与 live 目录下的文件一一对应，缺哪段就当那段没有：
 * <pre>
 * schema ← schema-results.json   {total, passed}
 * apply  ← apply-summary.json    {total, passed}
 * gate   ← gate-report.json      {passed, ...}
 * drift  ← drift-summary.json    {threshold, total, stable, breaking, knownBreaking, warningCases, cases[]}
 * cases  ← drift/CASE-ID.json    {caseId: {driftScore, stable, breaking[], warnings[], info[]}}
 * </pre>
 */
@Data
@Schema(description = "发布 live 评测基线")
public class EvalRunPublishDTO {

    @NotBlank
    @Schema(description = "runId，与 live 目录名一致（字母数字 . _ -，最长 120）")
    private String runId;

    @Schema(description = "ISO-8601 完成时间；缺省取发布时刻")
    private String generatedAt;

    @Schema(description = "schema-results：{total, passed}")
    private JsonNode schema;

    @Schema(description = "apply-summary：{total, passed}")
    private JsonNode apply;

    @Schema(description = "gate-report：{passed}")
    private JsonNode gate;

    @Schema(description = "drift-summary：汇总与 cases 摘要数组")
    private JsonNode drift;

    @Schema(description = "用例漂移明细：caseId → {driftScore, stable, breaking[], warnings[], info[]}")
    private Map<String, JsonNode> cases;

    /**
     * 以下四个版本号让历史结论可复现：三个月后回看一次评测，
     * 能知道"当时用的是哪套口径"。只有 caseSetVersion 是不够的——
     * 判据、能力规则、评测器本身都会变，而它们直接决定"什么样算通过"。
     */
    @Schema(description = "质量判据版本（ai_eval_policy.version）")
    private String policyVersion;

    @Schema(description = "能力规则版本（ai_eval_capability_rules.version）")
    private String capabilityRuleVersion;

    @Schema(description = "用例集版本（冗余自 schema 段，便于检索）")
    private String caseSetVersion;

    @Schema(description = "评测器版本（脚本内的常量，口径变化时 +1）")
    private String evaluatorVersion;
}
