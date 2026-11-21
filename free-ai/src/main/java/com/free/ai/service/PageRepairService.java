package com.free.ai.service;

import com.free.ai.service.support.ParsedResult;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.validation.ValidationResult;

import java.time.Duration;

/**
 * 生成结果的自动修复。
 */
public interface PageRepairService {

    RepairOutcome repair(JsonNode schema, ValidationResult validation);

    RepairOutcome repair(JsonNode schema, ValidationResult validation, JsonNode resources);

    RepairOutcome repair(JsonNode schema, ValidationResult validation,
                         JsonNode resources, JsonNode referencePages);

    /**
     * 带显式超时的修复。
     * <p>
     * 修复轮跑在整条 SSE 的时间预算内部，必须能用「剩余预算」约束自身，
     * 否则一次慢修复就会顶穿总超时，SSE 直接断流、前端收不到任何事件。
     *
     * @param timeout 本次修复的超时；null 表示用 provider 默认值
     */
    RepairOutcome repair(JsonNode schema, ValidationResult validation,
                         JsonNode resources, JsonNode referencePages, Duration timeout);

    record RepairOutcome(ParsedResult parsed, int promptTokens, int completionTokens) {
    }
}
