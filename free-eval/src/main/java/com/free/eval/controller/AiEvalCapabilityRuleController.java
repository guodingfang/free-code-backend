package com.free.eval.controller;

import com.free.eval.service.EvalCapabilityRuleService;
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
 * 能力断言规则（L3）。
 * <p>
 * 存在的理由：原来的评测用例把「必须用某个接口 / 某个字段 / 某个字典码」写死，
 * 资源一改用例就失败，但页面其实没变差——那是判据绑死了资源名，不是质量下降。
 * 改成能力标签后，规则里只出现**平台组件类型与结构关系**，这两样稳定得多。
 */
@Tag(name = "AI 评测-能力规则", description = "需求能力标签 → 结构检查的映射；改口径不必改代码")
@RestController
@RequestMapping("/api/ai/eval/capability-rules")
@RequiredArgsConstructor
public class AiEvalCapabilityRuleController {

    private final EvalCapabilityRuleService evalCapabilityRuleService;

    @Operation(summary = "当前生效规则",
            description = "返回 rules（{capability: {checks:[{verb,...}]}}）与 source=mongo|bootstrap。"
                    + "库为空时给内置规则，保证冷启动可跑——但页面必须显示 source，"
                    + "否则「为什么改库不生效」会变成排查噩梦")
    @GetMapping("/active")
    public R<?> active() {
        return R.ok(evalCapabilityRuleService.active());
    }

    @Operation(summary = "规则版本列表", description = "不含 rules 明细，只给版本与能力数")
    @GetMapping("/list")
    public R<?> list() {
        return R.ok(Map.of("list", evalCapabilityRuleService.versions()));
    }

    @Operation(summary = "保存规则",
            description = "body: {version, rules:{capability:{checks:[{verb,...}]}}, note?, activate?}。"
                    + "保存前校验动词白名单——未知动词一律拒绝，"
                    + "因为拼错的动词会静默变成「永远通过」，比保存失败严重得多")
    @RequirePerm("ai:eval:manage")
    @PostMapping("/save")
    public R<?> save(@RequestBody Map<String, Object> body) {
        try {
            return R.ok(evalCapabilityRuleService.save(body, UserContext.getUsername()));
        } catch (IllegalArgumentException e) {
            return R.fail(ResultCode.PARAM_ERROR, e.getMessage());
        }
    }

    @Operation(summary = "切换生效版本")
    @RequirePerm("ai:eval:manage")
    @PostMapping("/activate")
    public R<?> activate(@RequestBody Map<String, Object> body) {
        String version = body == null ? null : String.valueOf(body.get("version"));
        try {
            return R.ok(evalCapabilityRuleService.activate(version, UserContext.getUsername()));
        } catch (IllegalArgumentException e) {
            return R.fail(ResultCode.NOT_FOUND, e.getMessage());
        }
    }

    @Operation(summary = "规则试跑（零 token）",
            description = "拿历史基线里的 PageSchema 求值，**不调模型、秒级返回**。"
                    + "body: {version?, baselineRunId?}。改一条规则立刻能看到会影响哪几条历史结果，"
                    + "没有它规则只敢由开发改")
    @PostMapping("/dry-run")
    public R<?> dryRun(@RequestBody(required = false) Map<String, Object> body) {
        try {
            return R.ok(evalCapabilityRuleService.dryRun(body));
        } catch (IllegalArgumentException e) {
            return R.fail(ResultCode.PARAM_ERROR, e.getMessage());
        }
    }

    @Operation(summary = "动词白名单", description = "供页面做下拉/校验，避免手写拼错")
    @GetMapping("/verbs")
    public R<?> verbs() {
        return R.ok(Map.of("list", com.free.eval.support.CapabilityRuleEngine.verbs()));
    }

    @Operation(summary = "按版本取规则明细")
    @GetMapping("/detail")
    public R<?> detail(@RequestParam String version) {
        var rules = evalCapabilityRuleService.rulesOf(version);
        if (rules == null) {
            return R.fail(ResultCode.NOT_FOUND, "规则版本不存在: " + version);
        }
        return R.ok(Map.of("version", version, "rules", rules));
    }
}
