package com.free.ai.validation;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 「值不值得再修一轮」的判定。
 * <p>
 * 这条规则管着修复成本：判定过宽会让每次生成都白烧一轮模型调用，
 * 过窄则回到「114 条 PROP_TYPE 永远不修」的老问题。
 */
class RepairPolicyTest {

    private ValidationResult result(List<ValidationIssue> errors, List<ValidationIssue> warnings) {
        return ValidationResult.builder()
                .validated(errors.isEmpty())
                .errors(errors == null ? new ArrayList<>() : errors)
                .warnings(warnings == null ? new ArrayList<>() : warnings)
                .catalogCoverage("high")
                .build();
    }

    private ValidationIssue issue(String code) {
        return ValidationIssue.builder().code(code).message(code).build();
    }

    @Test
    void errorsAlwaysTriggerRepair() {
        assertTrue(RepairPolicy.needsRepair(result(List.of(issue("SCHEMA_SHAPE")), List.of())));
    }

    @Test
    void propTypeWarningTriggersRepair() {
        // 这是本轮改动的核心：历史上 114 条 PROP_TYPE 因为「只按 errors 触发」而从不被修
        assertTrue(RepairPolicy.needsRepair(result(List.of(), List.of(issue("PROP_TYPE")))));
    }

    @Test
    void unknownPropWarningTriggersRepair() {
        assertTrue(RepairPolicy.needsRepair(result(List.of(), List.of(issue("UNKNOWN_PROP")))));
    }

    @Test
    void dataBindingWarningDoesNotTriggerRepair() {
        // NO_DATA_BINDING 要先在数据源管理里建资源，重新生成也改不了，白烧 token
        assertFalse(RepairPolicy.needsRepair(result(List.of(), List.of(issue("NO_DATA_BINDING")))));
    }

    @Test
    void searchFormAndFirstScreenWarningsTriggerRepair() {
        // 2026-12-23 山西训练：这两类问题模型改 events / defaultValue / autoLoad 就能修
        assertTrue(RepairPolicy.needsRepair(result(List.of(),
                List.of(issue("SEARCH_FORM_EVENTS_MISSING")))));
        assertTrue(RepairPolicy.needsRepair(result(List.of(),
                List.of(issue("SEARCH_FORM_FIELD_UNBOUND")))));
        assertTrue(RepairPolicy.needsRepair(result(List.of(),
                List.of(issue("FIRST_SCREEN_NO_DATA")))));
    }

    @Test
    void styleDefaultedWarningDoesNotTriggerRepair() {
        assertFalse(RepairPolicy.needsRepair(
                result(List.of(), List.of(issue("CONTRACT_STYLE_DEFAULTED")))));
    }

    @Test
    void cleanResultDoesNotTriggerRepair() {
        assertFalse(RepairPolicy.needsRepair(result(List.of(), List.of())));
    }

    @Test
    void nullResultDoesNotTriggerRepair() {
        assertFalse(RepairPolicy.needsRepair(null));
    }

    @Test
    void mixedWarningsStillTriggerWhenOneIsRepairable() {
        assertTrue(RepairPolicy.needsRepair(result(List.of(),
                List.of(issue("NO_DATA_BINDING"), issue("PROP_TYPE")))));
    }
}
