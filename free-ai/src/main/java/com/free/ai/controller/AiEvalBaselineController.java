package com.free.ai.controller;

import com.free.ai.model.document.AiEvalBaselineApproval;
import com.free.ai.model.dto.EvalBaselineApproveDTO;
import com.free.ai.service.EvalBaselineService;
import com.free.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@Tag(name = "AI 评测基线", description = "live 基线的审批与历史记录")
@RestController
@RequestMapping("/api/ai/eval/baseline")
@RequiredArgsConstructor
public class AiEvalBaselineController {

    private final EvalBaselineService evalBaselineService;

    @Operation(summary = "审批基线", description = "把指定 live run 标记为正式基线，重复审批会更新原因")
    @PostMapping("/approve")
    public R<Map<String, Object>> approve(@Valid @RequestBody EvalBaselineApproveDTO dto) {
        Long userId = com.free.common.security.UserContext.getUserId();
        String username = com.free.common.security.UserContext.getUsername();
        return R.ok(evalBaselineService.approve(dto, userId, username));
    }

    @Operation(summary = "基线审批记录", description = "按审批时间倒序，最多 20 条")
    @GetMapping("/approvals")
    public R<List<AiEvalBaselineApproval>> approvals() {
        return R.ok(evalBaselineService.list());
    }
}
