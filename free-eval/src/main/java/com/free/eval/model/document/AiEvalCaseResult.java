package com.free.eval.model.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDateTime;

/**
 * 一次 run 里**一道题**的结果。
 * <p>
 * <b>为什么从 {@code ai_eval_runs.payloadJson} 拆出来</b>：
 * 题目原来埋在 run 的大 JSON 里，于是"哪道题永远通过"这种问题根本查不了 ——
 * 只能把每次 run 整份读出来在内存里聚合，run 一多就不可行。
 * <p>
 * 拆开后健康度可以 Mongo 聚合：{@code group by caseId} 出通过率。
 * 题库因此能新陈代谢：永远通过的题（没有区分度）该被标出来。
 */
@Data
@Document("ai_eval_case_results")
public class AiEvalCaseResult {

    @Id
    private String id;

    @Indexed
    private String runId;

    /** 题目 id；注意**不是**题目内容 —— 题目可能已被禁用，但历史结果仍要留着 */
    @Indexed
    private String caseId;

    private String caseName;

    /** 当时的题库版本（题目改过之后，跨版本通过率不可直接比） */
    @Indexed
    private String setVersion;

    /** 页面是否"能用"（只看向运行时那几项硬检查） */
    private boolean usable;

    private boolean passed;

    /** 结构合法（只看 schemaChecks 那一组） */
    private boolean schemaValid;

    /** 需求符合率：expect 派生断言通过了几条 */
    private int requirementTotal;

    private int requirementPassed;

    private int latencyMs;

    /** 渲染烟测三态：passed / failed / not_run */
    private String renderStatus;

    private String failedJson;

    private String failedHardJson;

    private String observationsJson;

    private String checksJson;

    private LocalDateTime createdAt;
}
