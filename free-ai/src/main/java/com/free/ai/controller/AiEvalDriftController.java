package com.free.ai.controller;

import com.free.ai.model.dto.EvalRunPublishDTO;
import com.free.ai.service.EvalDriftService;
import com.free.common.core.R;
import com.free.common.security.UserContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@Tag(name = "AI 评测漂移", description = "P2 生成质量基线、漂移分数与用例详情；读取优先 Mongo，"
        + "发布由 run-p2-generation-eval.mjs 跑完自动提交")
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

    @Operation(summary = "live 基线列表", description = "按 generatedAt 倒序，limit 默认 20，最多 100")
    @GetMapping("/runs")
    public R<List<Map<String, Object>>> runs(@RequestParam(required = false, defaultValue = "20") int limit) {
        return R.ok(evalDriftService.runs(limit));
    }

    @Operation(summary = "趋势数据", description = "按 generatedAt 正序返回通过率、breaking、平均 driftScore")
    @GetMapping("/trend")
    public R<List<Map<String, Object>>> trend(@RequestParam(required = false, defaultValue = "20") int limit) {
        return R.ok(evalDriftService.trend(limit));
    }

    @Operation(summary = "看板数据源状态",
            description = "返回 live 目录、Mongo 与磁盘各有几个 run、当前取哪一侧、latest；"
                    + "空数据时 hint 说明原因")
    @GetMapping("/status")
    public R<Map<String, Object>> status() {
        return R.ok(evalDriftService.status());
    }

    @Operation(summary = "单个用例漂移详情", description = "返回 breaking / warnings / info；runId 或 caseId 非法时 data=null")
    @GetMapping("/detail")
    public R<Map<String, Object>> detail(@RequestParam String runId,
                                         @RequestParam String caseId) {
        return R.ok(evalDriftService.detail(runId, caseId));
    }

    @Operation(summary = "发布一次 live 基线",
            description = "由 scripts/eval/run-p2-generation-eval.mjs 跑完自动调用；同 runId 覆盖（幂等）。"
                    + "落 Mongo ai_eval_runs，看板优先读库，因此不依赖部署机挂载 live 目录")
    @PostMapping("/publish")
    public R<Map<String, Object>> publish(@Valid @RequestBody EvalRunPublishDTO dto) {
        return R.ok(evalDriftService.publish(dto, UserContext.getUserId(), UserContext.getUsername()));
    }
}
