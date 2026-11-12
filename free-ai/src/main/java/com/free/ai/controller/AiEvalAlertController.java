package com.free.ai.controller;

import com.free.ai.model.dto.EvalAlertRunDTO;
import com.free.ai.service.EvalAlertService;
import com.free.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@Tag(name = "AI 评测告警", description = "P2 生成质量告警配置、测试与按 run 触发")
@RestController
@RequestMapping("/api/ai/eval/alert")
@RequiredArgsConstructor
public class AiEvalAlertController {

    private final EvalAlertService evalAlertService;

    @Operation(summary = "告警配置", description = "只返回是否启用/是否配置，不返回 webhook")
    @GetMapping("/config")
    public R<Map<String, Object>> config() {
        return R.ok(evalAlertService.config());
    }

    @Operation(summary = "发送测试告警")
    @PostMapping("/test")
    public R<Map<String, Object>> test() {
        return R.ok(evalAlertService.test());
    }

    @Operation(summary = "按 run 触发告警", description = "不传 runId 时检查最新 run；健康或未配置时 sent=false")
    @PostMapping("/run")
    public R<Map<String, Object>> run(@RequestBody(required = false) EvalAlertRunDTO dto) {
        return R.ok(evalAlertService.notifyRun(dto == null ? null : dto.getRunId()));
    }
}
