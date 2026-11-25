package com.free.eval.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.eval.service.EvalCaseService;
import com.free.common.core.R;
import com.free.common.security.RequirePerm;
import com.free.common.security.UserContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 评测用例集（黄金集）。
 * <p>
 * 用例进库后前端能直接看到「我们在用哪些用例、各自要求什么」，
 * 评测脚本也从这里取用例（仓库里的 JSON 只作离线兜底）。
 */
@Tag(name = "AI 评测-用例集", description = "黄金集用例的查看、导入与版本切换")
@RestController
@RequestMapping("/api/ai/eval/cases")
@RequiredArgsConstructor
public class AiEvalCaseController {

    private final EvalCaseService evalCaseService;

    @Operation(summary = "当前生效用例集",
            description = "库为空时返回 code=0 + data=null，由调用方决定是否回落到仓库文件")
    @GetMapping("/active")
    public R<?> active() {
        return R.ok(evalCaseService.activeSetView());
    }

    @Operation(summary = "用例集版本列表", description = "不含 samples，只给版本与用例数")
    @GetMapping("/list")
    public R<?> list() {
        return R.ok(Map.of("list", evalCaseService.versions()));
    }

    @Operation(summary = "指定版本用例集", description = "含 samples，供脚本或前端查看具体断言")
    @GetMapping("/detail")
    public R<?> detail(@RequestParam String version) {
        Map<String, Object> view = evalCaseService.byVersionView(version);
        if (view == null) {
            return R.fail(com.free.common.constant.ResultCode.NOT_FOUND, "用例集版本不存在");
        }
        return R.ok(view);
    }

    @Operation(summary = "导入用例集",
            description = "body 与 p2-generation-golden-set.json 同构（version/purpose/environment/"
                    + "judging/knownGaps/samples）；同 version 重复导入为覆盖。"
                    + "activate=true 时立即切换为生效版本")
    @RequirePerm("ai:eval:manage")
    @PostMapping("/import")
    public R<?> importSet(@RequestBody JsonNode body,
                          @RequestParam(defaultValue = "true") boolean activate) {
        try {
            return R.ok(evalCaseService.importSet(body, UserContext.getUsername(), activate));
        } catch (IllegalArgumentException e) {
            return R.fail(com.free.common.constant.ResultCode.PARAM_ERROR, e.getMessage());
        }
    }

    @Operation(summary = "切换生效版本", description = "同一时刻只保留一个生效版本")
    @RequirePerm("ai:eval:manage")
    @PostMapping("/activate")
    public R<?> activate(@RequestBody Map<String, Object> body) {
        String version = body == null ? null : String.valueOf(body.get("version"));
        if (version == null || version.isBlank() || "null".equals(version)) {
            return R.fail(com.free.common.constant.ResultCode.PARAM_ERROR, "version 不能为空");
        }
        try {
            return R.ok(evalCaseService.activate(version, UserContext.getUsername()));
        } catch (IllegalArgumentException e) {
            return R.fail(com.free.common.constant.ResultCode.NOT_FOUND, e.getMessage());
        }
    }

    @Operation(summary = "新增或修改单条用例",
            description = "body: {version?, sample:{id, name, prompt, expect…}}；"
                    + "version 为空时改当前生效版本；id 已存在则覆盖，否则追加。"
                    + "id 与 prompt 必填 —— 没有需求原文的用例测不出任何东西")
    @RequirePerm("ai:eval:manage")
    @PostMapping("/save")
    public R<?> saveSample(@RequestBody JsonNode body) {
        if (body == null || !body.isObject()) {
            return R.fail(com.free.common.constant.ResultCode.PARAM_ERROR, "body 必须是 JSON 对象");
        }
        String version = body.path("version").asText(null);
        try {
            return R.ok(evalCaseService.upsertSample(version, body.get("sample"),
                    UserContext.getUsername()));
        } catch (IllegalArgumentException e) {
            return R.fail(com.free.common.constant.ResultCode.PARAM_ERROR, e.getMessage());
        }
    }

    @Operation(summary = "删除单条用例",
            description = "body: {version?, id}；删除最后一条会被拒绝（空用例集无法评测）")
    @RequirePerm("ai:eval:manage")
    @PostMapping("/delete")
    public R<?> deleteSample(@RequestBody Map<String, Object> body) {
        String version = body == null ? null : text(body.get("version"));
        String id = body == null ? null : text(body.get("id"));
        try {
            return R.ok(evalCaseService.deleteSample(version, id, UserContext.getUsername()));
        } catch (IllegalArgumentException e) {
            return R.fail(com.free.common.constant.ResultCode.PARAM_ERROR, e.getMessage());
        }
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String raw = String.valueOf(value);
        return raw.isBlank() || "null".equals(raw) ? null : raw;
    }
}
