package com.free.system.controller;

import com.free.common.core.R;
import com.free.system.model.dto.UserNamesDTO;
import com.free.system.model.dto.UserRolesDTO;
import com.free.system.model.vo.UserNameVO;
import com.free.system.model.vo.UserRolesVO;
import com.free.system.service.UserRoleQueryService;
import com.free.system.service.UserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 内部用户接口，仅供 free-page 等服务通过 Nacos 直连调用。
 * <p>
 * 网关只路由 /api/**，本接口不会被外部访问；业务服务在 compose 中也只 expose 不发布端口。
 * 返回结果不含密码、角色等字段。
 */
@Tag(name = "内部-用户", description = "服务间批量查询用户名，不经网关")
@RestController
@RequestMapping("/internal/users")
@RequiredArgsConstructor
public class InternalUserController {

    private final UserService userService;
    private final UserRoleQueryService userRoleQueryService;

    @Operation(summary = "批量查询用户名", description = "按用户 ID 批量返回 username / nickname，已删除用户不返回")
    @PostMapping("/names")
    public R<List<UserNameVO>> names(@Valid @RequestBody UserNamesDTO dto) {
        return R.ok(userService.namesByIds(dto.getIds()));
    }

    @Operation(summary = "查询用户角色", description = "供 free-page 做页面 ACL 的 role 判定，返回 roleIds / roleCodes")
    @PostMapping("/roles")
    public R<UserRolesVO> roles(@Valid @RequestBody UserRolesDTO dto) {
        return R.ok(userRoleQueryService.get(dto.getUserId()));
    }
}
