package com.free.eval.repository;

import com.free.eval.model.document.AiEvalCaseResult;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.time.LocalDateTime;
import java.util.List;

public interface AiEvalCaseResultRepository extends MongoRepository<AiEvalCaseResult, String> {

    List<AiEvalCaseResult> findByRunId(String runId);

    /** 健康度聚合的扫描入口：按时间窗口取全部逐题结果 */
    List<AiEvalCaseResult> findByCreatedAtAfter(LocalDateTime since);

    List<AiEvalCaseResult> findByCaseIdOrderByCreatedAtDesc(String caseId);

    long countByCaseId(String caseId);

    void deleteByRunId(String runId);
}
