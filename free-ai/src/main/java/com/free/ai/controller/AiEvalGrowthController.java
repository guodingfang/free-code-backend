package com.free.ai.controller;

import com.free.ai.service.EvalGrowthService;
import com.free.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * AI 自成长看板：生成质量是否在变好。
 * <p>
 * 与 {@code /api/ai/eval/drift/*} 的分工：
 * drift 是「每次跑评测」的宏观基线（一年几十条），回答「这版比上版好还是坏」；
 * growth 是「每次生成」的微观观测（一天几十条），回答「整体在变好还是变坏」。
 * <p>
 * ⚠️ 本控制器**只返回生成侧指标**。组件知识（平均置信度 / useWhen 覆盖率）
 * 由前端另外调 {@code GET /api/knowledge/components/knowledge/stats} 合并 ——
 * 那属于知识域的职责，跨服务塞进这里既要配 internal token，又让一个纯展示指标
 * 多一条可能失败的链路。前端一次拉两个接口即可。
 */
@Tag(name = "AI 评测-自成长", description = "生成质量的长期趋势；指纹变化处必须断线")
@RestController
@RequestMapping("/api/ai/eval/growth")
@RequiredArgsConstructor
public class AiEvalGrowthController {

    private final EvalGrowthService evalGrowthService;

    @Operation(summary = "成长汇总",
            description = "窗口内：尝试数 / 成功率 / 零错率 / 一次成型率 / 平均告警 / 类型问题比例 / 平均自修轮数。"
                    + "无数据时比率字段为 null 而非报错，前端据此显示空态。"
                    + "scene 支持前缀（如 page_），不传为全部场景；"
                    + "includeEval 默认 false —— 评测流量走同一接口，混进来会污染线上指标")
    @GetMapping("/summary")
    public R<?> summary(@RequestParam(defaultValue = "7") int days,
                        @RequestParam(required = false) String scene,
                        @RequestParam(defaultValue = "false") boolean includeEval) {
        return R.ok(evalGrowthService.summary(days, scene, includeEval));
    }

    @Operation(summary = "成长趋势",
            description = "按天聚合的趋势点，日期正序；fingerprintHash 变化说明环境变更，"
                    + "前端必须在变化处断开折线，否则趋势是假的。scene / includeEval 语义同 summary")
    @GetMapping("/trend")
    public R<?> trend(@RequestParam(defaultValue = "30") int days,
                      @RequestParam(required = false) String scene,
                      @RequestParam(defaultValue = "false") boolean includeEval) {
        return R.ok(evalGrowthService.trend(days, scene, includeEval));
    }
}
