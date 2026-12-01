package com.free.ai.controller;

import com.free.ai.service.QualityAdoptionService;
import com.free.ai.service.QualityOverviewService;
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

import java.util.List;
import java.util.Map;

/**
 * 生成质量：总览 / 采用率 / 建议队列。
 * <p>
 * 三个能力分别对应"结论"、"最有价值的缺失信号"、"闭环的中间产物"，
 * 与 `/api/ai/eval/*`（评测产物读写）分开：那个域的语义是"跑完存下来的结果"，
 * 这个域的语义是"质量本身与改进动作"。
 */
@Tag(name = "AI 生成质量", description = "总览结论、采用率采集、改进建议与效果回写")
@RestController
@RequestMapping("/api/ai/quality")
@RequiredArgsConstructor
public class AiQualityController {

    private final QualityOverviewService qualityOverviewService;
    private final QualityAdoptionService qualityAdoptionService;

    @Operation(summary = "质量总览",
            description = "一屏回答四个问题：能不能下结论（health）/ 线上在变好还是变坏（growth）/"
                    + "最近评测覆盖多少（eval）/ 待处理什么（pending）。"
                    + "各数据块独立兜底，任一块失败只影响那一格")
    @GetMapping("/overview")
    public R<?> overview(@RequestParam(defaultValue = "7") int days) {
        return R.ok(qualityOverviewService.overview(days));
    }

    @Operation(summary = "上报采用结果",
            description = "用户在编辑器保存/应用 AI 生成结果时调用。action ∈ asIs / edited / discarded。"
                    + "这是唯一能回答「质量行不行」的信号——结构合法只说明能编译，"
                    + "只有人真的用了才说明有用。幂等：以最后一次为准。"
                    + "pageId 可选：填了就能把「人最终保存的那一版页面」与这次生成对上，"
                    + "是用例飞轮的原料（现在只记录，暂不消费）。"
                    + "匹配不到观测点时返回 updated=false 而不是报错（埋点不能打扰保存流程）")
    @PostMapping("/adoption")
    public R<?> adoption(@RequestBody Map<String, Object> body) {
        try {
            return R.ok(qualityAdoptionService.report(body));
        } catch (IllegalArgumentException e) {
            // 参数错必须是 1001：不捕获会落到全局兜底变成 5000「服务端未知异常」，
            // 前端会当成后端故障去重试/告警，而后端日志里只有一条看不懂的堆栈。
            return R.fail(com.free.common.constant.ResultCode.PARAM_ERROR, e.getMessage());
        }
    }
}
