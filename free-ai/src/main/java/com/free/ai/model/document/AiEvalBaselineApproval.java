package com.free.ai.model.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDateTime;

@Data
@Document(collection = "ai_eval_baseline_approvals")
public class AiEvalBaselineApproval {

    @Id
    private String id;

    @Indexed(unique = true)
    private String runId;

    private String reason;
    private String approvedBy;
    private LocalDateTime approvedAt;
}
