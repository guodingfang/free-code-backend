package com.free.ai.service;
import com.free.ai.service.support.ParsedResult;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.validation.ValidationResult;

/**
 * 生成结果的自动修复。
 */
public interface PageRepairService {

    RepairOutcome repair(JsonNode schema, ValidationResult validation);

    RepairOutcome repair(JsonNode schema, ValidationResult validation, JsonNode resources);

    RepairOutcome repair(JsonNode schema, ValidationResult validation,
                         JsonNode resources, JsonNode referencePages);

    record RepairOutcome(ParsedResult parsed, int promptTokens, int completionTokens) {
    }
}
