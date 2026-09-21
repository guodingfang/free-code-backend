package com.free.system.controller;

import com.free.common.core.R;
import com.free.common.security.UserContext;
import com.free.system.model.dto.ExchangeDTO;
import com.free.system.model.dto.LoginDTO;
import com.free.system.model.dto.RefreshTokenDTO;
import com.free.system.model.dto.TicketDTO;
import com.free.system.model.vo.LoginVO;
import com.free.system.model.vo.MeVO;
import com.free.system.model.vo.RefreshVO;
import com.free.system.model.vo.TicketVO;
import com.free.system.service.AuthService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "认证管理", description = "登录/登出/刷新令牌/票据兑换/当前用户信息")
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;

    @Operation(summary = "用户登录", description = "校验用户名密码，返回 JWT token + refreshToken")
    @PostMapping("/login")
    public R<LoginVO> login(@Valid @RequestBody LoginDTO dto) {
        return R.ok(authService.login(dto));
    }

    @Operation(summary = "刷新令牌", description = "用 refreshToken 换取新的 token + refreshToken（旋转）")
    @PostMapping("/refresh")
    public R<RefreshVO> refresh(@Valid @RequestBody RefreshTokenDTO dto) {
        return R.ok(authService.refresh(dto.getRefreshToken()));
    }

    @Operation(summary = "用户登出", description = "将当前 token 加入黑名单，提升 epoch 使所有 refreshToken 失效")
    @PostMapping("/logout")
    public R<Void> logout(HttpServletRequest request, @RequestBody(required = false) RefreshTokenDTO dto) {
        String token = extractToken(request);
        String refreshToken = dto != null ? dto.getRefreshToken() : null;
        authService.logout(token, refreshToken);
        return R.ok();
    }

    @Operation(summary = "获取当前用户信息", description = "返回当前登录用户的个人信息和权限码列表")
    @GetMapping("/user")
    public R<MeVO> user() {
        Long userId = UserContext.getUserId();
        return R.ok(authService.me(userId));
    }

    @Operation(summary = "签发一次性票据", description = "为跨应用登录态签发一次性票据（60s有效）")
    @PostMapping("/ticket")
    public R<TicketVO> ticket(@Valid @RequestBody TicketDTO dto) {
        Long userId = UserContext.getUserId();
        String username = UserContext.getUsername();
        // jti 从网关注入的 header 获取
        String jti = UserContext.getJti();
        return R.ok(authService.ticket(userId, username, jti, dto));
    }

    @Operation(summary = "票据兑换 token", description = "用一次性票据兑换 JWT token + refreshToken（白名单免鉴权）")
    @PostMapping("/exchange")
    public R<LoginVO> exchange(@Valid @RequestBody ExchangeDTO dto) {
        return R.ok(authService.exchange(dto));
    }

    private String extractToken(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith("Bearer ")) {
            return header.substring(7);
        }
        return null;
    }
}
