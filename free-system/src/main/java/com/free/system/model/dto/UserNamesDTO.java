package com.free.system.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/**
 * 内部接口：按用户 ID 批量查询用户名。
 * <p>
 * 仅用于服务间调用，不经网关；ids 上限 200，避免单次请求过大。
 */
@Data
@Schema(description = "批量查询用户名称请求")
public class UserNamesDTO {

    @Schema(description = "用户 ID 列表")
    @Size(max = 200, message = "单次最多查询 200 个用户")
    private List<Long> ids;
}
