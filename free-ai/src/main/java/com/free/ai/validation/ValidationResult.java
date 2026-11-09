package com.free.ai.validation;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * 生成结果的确定性校验报告，放在 {@code done.result.validation}。
 * <p>
 * {@code validated=true} 只表示后端完成了「结构 + 引用」校验，
 * 不担保渲染正确，也不担保业务语义正确。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ValidationResult {

    private boolean validated;
    private List<ValidationIssue> errors;
    private List<ValidationIssue> warnings;
    /** high / medium / low：有契约的组件占比，仅提示强度 */
    private String catalogCoverage;

    public static ValidationResult empty(String coverage) {
        return new ValidationResult(true, new ArrayList<>(), new ArrayList<>(), coverage);
    }
}
