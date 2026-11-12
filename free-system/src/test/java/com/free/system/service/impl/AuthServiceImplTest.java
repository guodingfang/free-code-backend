package com.free.system.service.impl;

import com.auth0.jwt.interfaces.DecodedJWT;
import com.free.common.exception.BusinessException;
import com.free.system.convert.AuthConverter;
import com.free.system.mapper.SysMenuMapper;
import com.free.system.mapper.SysRoleMapper;
import com.free.system.mapper.SysRoleMenuMapper;
import com.free.system.mapper.SysUserMapper;
import com.free.system.mapper.SysUserRoleMapper;
import com.free.system.model.dto.LoginDTO;
import com.free.system.model.entity.SysUser;
import com.free.system.service.JwtService;
import com.free.system.service.SessionService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.security.crypto.bcrypt.BCrypt;

import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AuthServiceImplTest {

    @Mock private SysUserMapper userMapper;
    @Mock private SysUserRoleMapper userRoleMapper;
    @Mock private SysRoleMenuMapper roleMenuMapper;
    @Mock private SysMenuMapper menuMapper;
    @Mock private SysRoleMapper roleMapper;
    @Mock private JwtService jwtService;
    @Mock private SessionService sessionService;
    @Mock private StringRedisTemplate redisTemplate;
    @Mock private AuthConverter authConverter;
    @Mock private ValueOperations<String, String> valueOps;

    @InjectMocks private AuthServiceImpl authService;

    @Test
    void disabledAccountCannotLogin() {
        SysUser user = new SysUser();
        user.setId(9L);
        user.setUsername("bob");
        user.setStatus(0);
        user.setPassword(BCrypt.hashpw("secret", BCrypt.gensalt()));
        when(userMapper.selectOne(any())).thenReturn(user);

        LoginDTO dto = new LoginDTO();
        dto.setUsername("bob");
        dto.setPassword("secret");

        assertThatThrownBy(() -> authService.login(dto))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("账号已停用");
        verifyNoInteractions(jwtService);
    }

    @Test
    void logoutIgnoresUnverifiableAccessToken() {
        // 伪造/过期 token 验签失败 → 不得据此提升任何用户的会话 epoch
        when(jwtService.verify("forged")).thenReturn(null);

        authService.logout("forged", null);

        verify(jwtService, never()).decodeToken(any());
        verifyNoInteractions(sessionService);
        verifyNoInteractions(redisTemplate);
    }

    @Test
    void logoutBlacklistsVerifiedTokenAndRevokesUser() {
        DecodedJWT jwt = mock(DecodedJWT.class);
        when(jwtService.verify("good")).thenReturn(jwt);
        when(jwtService.getJti(jwt)).thenReturn("jti-1");
        when(jwtService.getRemainingSeconds(jwt)).thenReturn(120L);
        when(jwtService.getUserId(jwt)).thenReturn(7L);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);

        authService.logout("good", null);

        verify(valueOps).set("auth:token:blacklist:jti-1", "1", 120L, TimeUnit.SECONDS);
        verify(sessionService).revokeAll(7L);
    }

    @Test
    void logoutWithRefreshTokenRevokesUserEvenWithoutAccessToken() {
        when(jwtService.validateRefreshToken("rt")).thenReturn(7L);
        when(jwtService.verify(null)).thenReturn(null);

        authService.logout(null, "rt");

        verify(jwtService).deleteRefreshToken("rt");
        verify(sessionService).revokeAll(7L);
    }

    @Test
    void refreshRejectsRevokedSession() {
        when(jwtService.validateRefreshToken("rt")).thenReturn(7L);
        when(jwtService.getRefreshTokenIssuedAt("rt")).thenReturn(100L);
        when(sessionService.isRevoked(7L, 100L)).thenReturn(true);

        assertThatThrownBy(() -> authService.refresh("rt"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("会话已失效");
        verify(jwtService).deleteRefreshToken("rt");
        verifyNoInteractions(userMapper);
    }
}
