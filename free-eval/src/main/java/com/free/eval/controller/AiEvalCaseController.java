package com.free.eval.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.common.core.R;
import com.free.common.security.RequirePerm;
import com.free.common.security.UserContext;
import com.free.eval.model.document.AiEvalCase;
import com.free.eval.service.EvalCaseService;
import com.free.eval.service.EvalPolicyService;
import com.free.eval.support.EvalCheckCatalog;
import com.free.eval.support.EvalJson;
import com.free.eval.support.EvalJudge;
import com.free.eval.support.PolicyChecks;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 题库：版本 + 题目（拆表后每题一个文档）。
 * <p>
 * <b>与旧接口的差别</b>：不再整份导入/覆盖 {@code samplesJson}，而是按题目粒度增删改查。
 * 这样两个人同时改两道题不会互相覆盖，也能单独统计"哪道题永远通过"。
 */
@Tag(name = "AI 评测-题库", description = "版本管理 + 题目增删改查（每题一个文档）")
@RestController
@RequestMapping("/api/ai/eval/cases")
@RequiredArgsConstructor
public class AiEvalCaseController {

    private final EvalCaseService evalCaseService;
    private final com.free.eval.service.EvalCaseHealthService caseHealthService;
    private final EvalPolicyService evalPolicyService;
    private final EvalJson evalJson;

    @Operation(summary = "当前生效题库（含全部题目）",
            description = "没有生效版本时 code=0 + data.version=null + samples=[]，"
                    + "而不是报错 —— 「还没建题库」是正常状态")
    @GetMapping("/active")
    public R<?> active() {
        return R.ok(evalCaseService.activeSetView());
    }

    @Operation(summary = "题库版本列表", description = "含每版的 active 题目数与总题目数")
    @GetMapping("/list")
    public R<?> list() {
        return R.ok(Map.of("list", evalCaseService.versions()));
    }

    @Operation(summary = "题库版本详情（含题目）")
    @GetMapping("/detail")
    public R<?> detail(@RequestParam String version) {
        try {
            return R.ok(evalCaseService.byVersionView(version));
        } catch (IllegalArgumentException e) {
            return R.fail(com.free.common.constant.ResultCode.NOT_FOUND, e.getMessage());
        }
    }

    @Operation(summary = "题目列表",
            description = "version 为空取生效版本；status: active / disabled（空则全部）")
    @GetMapping("/cases")
    public R<?> cases(@RequestParam(required = false) String version,
                      @RequestParam(required = false) String status) {
        return R.ok(Map.of("list", evalCaseService.listCases(version, status)));
    }

    @Operation(summary = "单题详情")
    @GetMapping("/case")
    public R<?> caseDetail(@RequestParam String id) {
        Map<String, Object> row = evalCaseService.caseDetail(id);
        return row == null
                ? R.fail(com.free.common.constant.ResultCode.NOT_FOUND, "题目不存在: " + id)
                : R.ok(row);
    }

    @Operation(summary = "创建题库版本", description = "body: {version, purpose?, activate?}")
    @RequirePerm("ai:eval:manage")
    @PostMapping("/sets")
    public R<?> createSet(@RequestBody Map<String, Object> body) {
        String version = body == null ? null : text(body.get("version"));
        String purpose = body == null ? null : text(body.get("purpose"));
        boolean activate = body == null || !"false".equals(String.valueOf(body.get("activate")));
        try {
            return R.ok(evalCaseService.createSet(version, purpose,
                    UserContext.getUsername(), activate));
        } catch (IllegalArgumentException e) {
            return R.fail(com.free.common.constant.ResultCode.PARAM_ERROR, e.getMessage());
        }
    }

    @Operation(summary = "删除一个题库版本（连同题目）",
            description = "query: version, force。**拒绝删正在生效的版本** —— "
                    + "那会让评测在没有提示的情况下没有可跑用例，而那个状态看起来"
                    + "跟「题库是空的」一样，很难定位。有题时必须带 force=true。"
                    + "建错的空版本可以借此清掉")
    @RequirePerm("ai:eval:manage")
    @PostMapping("/sets/delete")
    public R<?> deleteSet(@RequestParam String version,
                          @RequestParam(defaultValue = "false") boolean force) {
        try {
            return R.ok(evalCaseService.deleteSet(version, force, UserContext.getUsername()));
        } catch (IllegalArgumentException e) {
            return R.fail(com.free.common.constant.ResultCode.NOT_FOUND, e.getMessage());
        } catch (IllegalStateException e) {
            return R.fail(com.free.common.constant.ResultCode.BUSINESS_ERROR, e.getMessage());
        }
    }

    @Operation(summary = "切换生效版本", description = "同一时刻只保留一个生效版本")
    @RequirePerm("ai:eval:manage")
    @PostMapping("/activate")
    public R<?> activate(@RequestBody Map<String, Object> body) {
        String version = body == null ? null : text(body.get("version"));
        if (version == null) {
            return R.fail(com.free.common.constant.ResultCode.PARAM_ERROR, "version 不能为空");
        }
        try {
            return R.ok(evalCaseService.activate(version, UserContext.getUsername()));
        } catch (IllegalArgumentException e) {
            return R.fail(com.free.common.constant.ResultCode.NOT_FOUND, e.getMessage());
        }
    }

    @Operation(summary = "新增或更新一道题",
            description = "body: {version, sample:{id?, name?, category?, scene?, moduleId?, "
                    + "prompt, expect, expectNotes?, source?, provenance?, status?}}。"
                    + "**prompt 必填** —— 没有需求原文的题测不出任何东西。"
                    + "id 已存在则覆盖，否则新增（不传 id 会自动生成 C-xxx）")
    @RequirePerm("ai:eval:manage")
    @PostMapping("/save")
    public R<?> saveCase(@RequestBody JsonNode body) {
        if (body == null || !body.isObject()) {
            return R.fail(com.free.common.constant.ResultCode.PARAM_ERROR, "body 必须是 JSON 对象");
        }
        String version = body.path("version").asText(null);
        JsonNode sample = body.get("sample");
        if (sample == null || !sample.isObject()) {
            return R.fail(com.free.common.constant.ResultCode.PARAM_ERROR, "sample 必须是对象");
        }
        if (!sample.hasNonNull("prompt") || sample.path("prompt").asText("").isBlank()) {
            return R.fail(com.free.common.constant.ResultCode.PARAM_ERROR,
                    "prompt 不能为空（没有需求原文的题测不出任何东西）");
        }
        try {
            return R.ok(evalCaseService.upsertCase(version, sample, UserContext.getUsername()));
        } catch (IllegalArgumentException e) {
            return R.fail(com.free.common.constant.ResultCode.PARAM_ERROR, e.getMessage());
        }
    }

    @Operation(summary = "删除一道题",
            description = "body: {id}。**不会**因为删光了而拒绝 —— "
                    + "题库清空是允许的状态（执行器会返回 0 样本）")
    @RequirePerm("ai:eval:manage")
    @PostMapping("/delete")
    public R<?> deleteCase(@RequestBody Map<String, Object> body) {
        String id = body == null ? null : text(body.get("id"));
        try {
            return R.ok(evalCaseService.deleteCase(id, UserContext.getUsername()));
        } catch (IllegalArgumentException e) {
            return R.fail(com.free.common.constant.ResultCode.PARAM_ERROR, e.getMessage());
        }
    }

    @Operation(summary = "启用/禁用一道题",
            description = "body: {id, status: active|disabled}。"
                    + "禁用后不参与评测，但历史 run 仍能对上（题目不删）")
    @RequirePerm("ai:eval:manage")
    @PostMapping("/status")
    public R<?> setStatus(@RequestBody Map<String, Object> body) {
        String id = body == null ? null : text(body.get("id"));
        String status = body == null ? null : text(body.get("status"));
        try {
            return R.ok(evalCaseService.setCaseStatus(id, status, UserContext.getUsername()));
        } catch (IllegalArgumentException e) {
            return R.fail(com.free.common.constant.ResultCode.PARAM_ERROR, e.getMessage());
        }
    }

    @Operation(summary = "expect 合法键（含效力与废弃原因）",
            description = "给写题的人/AI 一个权威清单：哪些键真的影响判定、哪些已退役")
    @GetMapping("/keys")
    public R<?> keys() {
        // 检查码字典：前端据此把 failedHardChecks 翻成「原因 + 建议」；
        // 新增检查码时只改 EvalCheckCatalog，不必等前端发版。
        JsonNode policy = evalJson.valueToTree(evalPolicyService.activePolicy());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("keys", com.free.eval.support.ExpectKeys.effects());
        body.put("active", AiEvalCase.STATUS_ACTIVE);
        body.put("disabled", AiEvalCase.STATUS_DISABLED);
        body.put("usableChecks", new ArrayList<>(EvalJudge.usableChecks(policy)));
        body.put("schemaChecks", new ArrayList<>(PolicyChecks.schemaChecks(policy)));
        body.put("checks", EvalCheckCatalog.dictionary());
        return R.ok(body);
    }

    @Operation(summary = "题库健康度",
            description = "逐题通过率与结论：healthy / too_easy（永远通过，没有区分度，"
                    + "建议加难度或禁用）/ too_hard（永远不过，可能是题本身有问题）/ "
                    + "stale（从未跑过）。少于 3 次不下结论 —— 一次通过就判 too_easy 会误杀新题")
    @RequirePerm("ai:eval:manage")
    @GetMapping("/health")
    public R<?> health(@RequestParam(defaultValue = "30") int days) {
        return R.ok(caseHealthService.health(days));
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String raw = String.valueOf(value);
        return raw.isBlank() || "null".equals(raw) ? null : raw;
    }
}
