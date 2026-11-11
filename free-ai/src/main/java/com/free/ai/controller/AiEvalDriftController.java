package com.free.ai.controller;

import com.free.ai.service.EvalDriftService;
import com.free.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@Tag(name = "AI 评测漂移", description = "P2 生成质量基线、漂移分数与用例详情，只读")
@RestController
@RequestMapping("/api/ai/eval/drift")
@RequiredArgsConstructor
public class AiEvalDriftController {

    private final EvalDriftService evalDriftService;

    @Operation(summary = "最近一次 live 基线", description = "包含通过率、gate、drift 汇总与用例列表；无数据时 data=null")
    @GetMapping("/latest")
    public R<Map<String, Object>> latest() {
        return R.ok(evalDriftService.latest());
    }

    @Operation(summary = "live 基线列表", description = "按 runId 倒序，limit 默认 20，最多 100")
    @GetMapping("/runs")
    public R<List<Map<String, Object>>> runs(@RequestParam(required = false, defaultValue = "20") int limit) {
        return R.ok(evalDriftService.runs(limit));
    }

    @Operation(summary = "趋势数据", description = "按 runId 正序返回通过率、breaking、平均 driftScore")
    @GetMapping("/trend")
    public R<List<Map<String, Object>>> trend(@RequestParam(required = false, defaultValue = "20") int limit) {
        return R.ok(evalDriftService.trend(limit));
    }

    @Operation(summary = "单个用例漂移详情", description = "返回 breaking / warnings / info；runId 或 caseId 非法时 data=null")
    @GetMapping("/detail")
    public R<Map<String, Object>> detail(@RequestParam String runId,
                                         @RequestParam String caseId) {
        return R.ok(evalDriftService.detail(runId, caseId));
    }
}
