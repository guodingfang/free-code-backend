package com.free.ai.service;

import com.free.ai.model.document.AiEvalBaselineApproval;
import com.free.ai.model.dto.EvalBaselineApproveDTO;

import java.util.List;
import java.util.Map;

/**
 * 评测基线审批。
 */
public interface EvalBaselineService {

    Map<String, Object> approve(EvalBaselineApproveDTO dto, Long userId, String username);

    List<AiEvalBaselineApproval> list();
}
