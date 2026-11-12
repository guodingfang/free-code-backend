package com.free.ai.repository;

import com.free.ai.model.document.AiEvalBaselineApproval;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;
import java.util.Optional;

public interface AiEvalBaselineApprovalRepository extends MongoRepository<AiEvalBaselineApproval, String> {

    Optional<AiEvalBaselineApproval> findByRunId(String runId);

    List<AiEvalBaselineApproval> findTop20ByOrderByApprovedAtDesc();
}
