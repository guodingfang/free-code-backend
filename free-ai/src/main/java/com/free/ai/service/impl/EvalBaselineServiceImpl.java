package com.free.ai.service.impl;
import com.free.ai.service.EvalBaselineService;
import com.free.ai.service.EvalDriftService;

import com.free.ai.model.document.AiEvalBaselineApproval;
import com.free.ai.model.dto.EvalBaselineApproveDTO;
import com.free.ai.repository.AiEvalBaselineApprovalRepository;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * live 基线审批记录：基线不能自动覆盖，必须由人确认。
 */
@Service
@RequiredArgsConstructor
public class EvalBaselineServiceImpl implements EvalBaselineService {

    private final EvalDriftService evalDriftService;
    private final AiEvalBaselineApprovalRepository repository;

    public Map<String, Object> approve(EvalBaselineApproveDTO dto, Long userId, String username) {
        Map<String, Object> run = evalDriftService.run(dto.getRunId());
        if (run == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "live run 不存在: " + dto.getRunId());
        }
        AiEvalBaselineApproval approval = repository.findByRunId(dto.getRunId())
                .orElseGet(AiEvalBaselineApproval::new);
        approval.setRunId(dto.getRunId());
        approval.setReason(dto.getReason());
        approval.setApprovedBy(StringUtils.hasText(username) ? username : String.valueOf(userId));
        approval.setApprovedAt(LocalDateTime.now());
        AiEvalBaselineApproval saved = repository.save(approval);
        return toMap(saved);
    }

    public List<AiEvalBaselineApproval> list() {
        return repository.findTop20ByOrderByApprovedAtDesc();
    }

    private Map<String, Object> toMap(AiEvalBaselineApproval approval) {
        return Map.of(
                "id", approval.getId() == null ? "" : approval.getId(),
                "runId", approval.getRunId() == null ? "" : approval.getRunId(),
                "reason", approval.getReason() == null ? "" : approval.getReason(),
                "approvedBy", approval.getApprovedBy() == null ? "" : approval.getApprovedBy(),
                "approvedAt", approval.getApprovedAt() == null ? "" : approval.getApprovedAt().toString()
        );
    }
}