package com.free.eval.controller;

import com.free.eval.service.EvalRegressionService;
import com.free.common.constant.ResultCode;
import com.free.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 可用率回归看板：替代原来的「基线漂移」。
 * <p>
 * 漂移比的是结构快照（接口/字段增减），会把「换了个等价接口」算成破坏性变更；
 * 回归比的是**可用率本身** —— 上次 11/11 可用、这次 9/11，退步了哪几条，一眼能看出来。
 */
@Tag(name = "AI 评测-可用率回归", description = "历次评测的可用率序列与退步用例；替代结构漂移")
@RestController
@RequestMapping("/api/ai/eval/regression")
@RequiredArgsConstructor
public class AiEvalRegressionController {

    private final EvalRegressionService evalRegressionService;

    @Operation(summary = "可用率回归",
            description = "返回 points（按时间正序的可用率序列）、latest / previous、delta、"
                    + "regressed（上次可用这次不可用的用例）、fixed（反过来）。"
                    + "相邻两次 metricVersion 不同时 delta 为 null 且 crossMetricVersion=true —— "
                    + "口径变了比率不可比，前端应断线而不是画成下跌")
    @GetMapping("/latest")
    public R<?> latest(@RequestParam(defaultValue = "20") int limit) {
        return R.ok(evalRegressionService.latest(limit));
    }

    @Operation(summary = "单次评测的逐用例可用明细")
    @GetMapping("/cases")
    public R<?> cases(@RequestParam String runId) {
        if (!StringUtils.hasText(runId)) {
            return R.fail(ResultCode.PARAM_ERROR, "runId 不能为空");
        }
        return R.ok(java.util.Map.of("list", evalRegressionService.cases(runId)));
    }

    @Operation(summary = "两臂对照（开/关规则、或任意两次 run）",
            description = "a=基线臂、b=候选臂；只比两次都测过的用例。"
                    + "返回 usableDelta / requirementDelta / fixed / regressed / verdict。"
                    + "这是唯一能证明「改动真的让生成变好」的入口 —— 其余都是相关性")
    @GetMapping("/compare")
    public R<?> compare(@RequestParam String a, @RequestParam String b) {
        if (!StringUtils.hasText(a) || !StringUtils.hasText(b)) {
            return R.fail(ResultCode.PARAM_ERROR, "a / b 都要给（两次 runId）");
        }
        return R.ok(evalRegressionService.compare(a, b));
    }
}
