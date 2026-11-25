package com.free.eval.controller;

import com.free.eval.service.EvalPolicyService;
import com.free.common.constant.ResultCode;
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
 * 生成质量判据（进库，不写死在代码里）。
 * <p>
 * 判据决定「什么算可用」：哪些检查项进可用率、哪些组件必须有数据来源、可用率低于多少算回退、
 * 哪些用例允许暂时不可用。改这些**不应该改代码**，所以做成接口。
 */
@Tag(name = "AI 评测-质量判据", description = "可用率判据的查看与变更；改判据不必改代码")
@RestController
@RequestMapping("/api/ai/eval/policy")
@RequiredArgsConstructor
public class AiEvalPolicyController {

    private final EvalPolicyService evalPolicyService;

    @Operation(summary = "当前生效判据",
            description = "返回 usableChecks（决定可用）、schemaChecks（决定结构合法）、"
                    + "dataComponentTypes、minUsableRate、allowedUnusableCases、"
                    + "driftThreshold（漂移阈值，默认 0.35）、allowedBreaking（允许破坏性变更的用例）、"
                    + "defaultMaxWarnings，以及 source=mongo|bootstrap。"
                    + "库为空时给内置默认值，保证冷启动可跑 —— 但页面要显示 source，"
                    + "否则「为什么改库不生效」会变成排查噩梦")
    @GetMapping("/active")
    public R<?> active() {
        return R.ok(evalPolicyService.activePolicy());
    }

    @Operation(summary = "判据版本列表")
    @GetMapping("/list")
    public R<?> list() {
        return R.ok(Map.of("list", evalPolicyService.versions()));
    }

    @Operation(summary = "保存判据",
            description = "body: {version, usableChecks, schemaChecks?, dataComponentTypes?, "
                    + "minUsableRate?, allowedUnusableCases?, driftThreshold?, allowedBreaking?, "
                    + "defaultMaxWarnings?}；activate 缺省 true。"
                    + "usableChecks 不能为空 —— 空表意味着任何结果都算可用，比没有判据更危险")
    @RequirePerm("ai:eval:manage")
    @PostMapping("/save")
    public R<?> save(@RequestBody Map<String, Object> body,
                     @RequestParam(defaultValue = "true") boolean activate) {
        try {
            return R.ok(evalPolicyService.save(body, UserContext.getUsername(), activate));
        } catch (IllegalArgumentException e) {
            return R.fail(ResultCode.PARAM_ERROR, e.getMessage());
        }
    }

    @Operation(summary = "切换生效判据版本")
    @RequirePerm("ai:eval:manage")
    @PostMapping("/activate")
    public R<?> activate(@RequestBody Map<String, Object> body) {
        String version = body == null ? null : String.valueOf(body.get("version"));
        if (version == null || version.isBlank() || "null".equals(version)) {
            return R.fail(ResultCode.PARAM_ERROR, "version 不能为空");
        }
        try {
            return R.ok(evalPolicyService.activate(version, UserContext.getUsername()));
        } catch (IllegalArgumentException e) {
            return R.fail(ResultCode.NOT_FOUND, e.getMessage());
        }
    }
}
