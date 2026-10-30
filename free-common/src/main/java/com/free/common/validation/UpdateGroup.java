package com.free.common.validation;

/**
 * 更新操作校验分组。
 *
 * <p>UpdateDTO 继承 CreateDTO 后，CreateDTO 上的 {@code @NotBlank} 等约束默认属于 Default 分组，
 * 更新接口若用 {@code @Valid} 会被一并校验，导致部分字段更新失败。
 * 更新接口改用 {@code @Validated(UpdateGroup.class)} 后只校验标注了该分组的约束
 * （通常是 UpdateDTO 自己的 id），CreateDTO 继承来的创建期必填约束不再生效。
 */
public interface UpdateGroup {
}
