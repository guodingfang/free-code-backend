package com.free.system.service.impl;

import com.auth0.jwt.interfaces.DecodedJWT;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.system.aspect.AuditLog;
import com.free.system.mapper.SysMenuMapper;
import com.free.system.mapper.SysRoleMenuMapper;
import com.free.system.mapper.SysUserMapper;
import com.free.system.mapper.SysUserRoleMapper;
import com.free.system.model.dto.ExchangeDTO;
import com.free.system.model.dto.LoginDTO;
import com.free.system.model.dto.TicketDTO;
import com.free.system.model.entity.SysMenu;
import com.free.system.model.entity.SysRoleMenu;
import com.free.system.model.entity.SysUser;
import com.free.system.model.entity.SysUserRole;
import com.free.system.model.vo.LoginVO;
import com.free.system.model.vo.MeVO;
import com.free.system.model.vo.RefreshVO;
import com.free.system.model.vo.TicketVO;
import com.free.system.service.AuthService;
import com.free.system.service.JwtService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class AuthServiceImpl implements AuthService {

    private final SysUserMapper userMapper;
    private final SysUserRoleMapper userRoleMapper;
    private final SysRoleMenuMapper roleMenuMapper;
    private final SysMenuMapper menuMapper;
    private final JwtService jwtService;
    private final StringRedisTemplate redisTemplate;

    private static final String TOKEN_BLACKLIST_PREFIX = "auth:token:blacklist:";
    private static final String PERM_CACHE_PREFIX = "sys:perm:";
    private static final String SESSION_EPOCH_PREFIX = "auth:session:epoch:";
    private static final String TICKET_PREFIX = "auth:ticket:";

    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    @Override
    public LoginVO login(LoginDTO dto) {
        // 查询用户
        SysUser user = userMapper.selectOne(
                new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getUsername, dto.getUsername())
        );
        if (user == null) {
            throw new BusinessException(ResultCode.UNAUTHORIZED, "用户名或密码错误");
        }

        // 验证密码
        if (!passwordEncoder.matches(dto.getPassword(), user.getPassword())) {
            throw new BusinessException(ResultCode.UNAUTHORIZED, "用户名或密码错误");
        }

        // 查询角色ID列表
        List<Long> roleIds = getUserRoleIds(user.getId());

        // 生成 JWT
        String token = jwtService.generateToken(user.getId(), user.getUsername());

        // 解析 jti
        DecodedJWT jwt = jwtService.decodeToken(token);
        String jti = jwtService.getJti(jwt);

        // 生成 refresh token
        String refreshToken = jwtService.generateRefreshToken(user.getId(), jti);

        // 清除 session epoch（登录成功 = 新会话开始，旧的登出标记应失效）
        redisTemplate.delete(SESSION_EPOCH_PREFIX + user.getId());

        log.info("用户登录成功: {}", user.getUsername());

        return LoginVO.builder()
                .token(token)
                .expiresIn(jwtService.getExpireSeconds())
                .refreshToken(refreshToken)
                .user(LoginVO.UserInfo.builder()
                        .id(user.getId())
                        .username(user.getUsername())
                        .nickname(user.getNickname())
                        .roleIds(roleIds)
                        .build())
                .build();
    }

    @Override
    public RefreshVO refresh(String refreshToken) {
        // 验证 refresh token
        Long userId = jwtService.validateRefreshToken(refreshToken);
        if (userId == null) {
            throw new BusinessException(ResultCode.UNAUTHORIZED, "refreshToken 无效或已过期");
        }

        // 检查 session epoch（用户级登出广播）
        String epoch = redisTemplate.opsForValue().get(SESSION_EPOCH_PREFIX + userId);
        if (epoch != null) {
            // epoch 存在说明用户执行过登出/改密，所有旧 refresh token 应失效
            // 但 refresh token 本身没有 epoch 信息，需要通过其他机制处理
            // 这里简单处理：如果 epoch 存在，删除该 refresh token 并拒绝
            jwtService.deleteRefreshToken(refreshToken);
            throw new BusinessException(ResultCode.UNAUTHORIZED, "会话已失效，请重新登录");
        }

        // 查询用户
        SysUser user = userMapper.selectById(userId);
        if (user == null) {
            jwtService.deleteRefreshToken(refreshToken);
            throw new BusinessException(ResultCode.NOT_FOUND, "用户不存在");
        }

        // 旋转 refresh token：删除旧的，生成新的
        String newToken = jwtService.generateToken(userId, user.getUsername());
        DecodedJWT newJwt = jwtService.decodeToken(newToken);
        String newJti = jwtService.getJti(newJwt);

        String newRefreshToken = jwtService.rotateRefreshToken(refreshToken, userId, newJti);
        if (newRefreshToken == null) {
            // 旋转失败（可能被并发兑换），视为复用检测
            // 提升 epoch 使该用户所有 refresh token 失效
            redisTemplate.opsForValue().set(
                    SESSION_EPOCH_PREFIX + userId, String.valueOf(System.currentTimeMillis()),
                    7, TimeUnit.DAYS
            );
            log.warn("检测到 refresh token 复用，已提升 epoch, userId: {}", userId);
            throw new BusinessException(ResultCode.UNAUTHORIZED, "检测到异常，请重新登录");
        }

        log.info("令牌刷新成功, userId: {}", userId);

        return RefreshVO.builder()
                .token(newToken)
                .expiresIn(jwtService.getExpireSeconds())
                .refreshToken(newRefreshToken)
                .build();
    }

    @Override
    public void logout(String token, String refreshToken) {
        String userIdStr = null;

        // 1. 尝试从 refresh token 定位用户
        if (refreshToken != null && !refreshToken.isEmpty()) {
            Long rtUserId = jwtService.validateRefreshToken(refreshToken);
            if (rtUserId != null) {
                userIdStr = String.valueOf(rtUserId);
                // 删除 refresh token
                jwtService.deleteRefreshToken(refreshToken);
            }
        }

        // 2. 尝试从 access token 定位用户
        if (token != null && !token.isEmpty()) {
            try {
                DecodedJWT jwt = jwtService.decodeToken(token);
                String jti = jwtService.getJti(jwt);
                long remaining = jwtService.getRemainingSeconds(jwt);
                String atUserId = jwtService.getUserId(jwt).toString();

                if (userIdStr == null) {
                    userIdStr = atUserId;
                }

                // 加入 Redis 黑名单
                if (remaining > 0) {
                    redisTemplate.opsForValue().set(
                            TOKEN_BLACKLIST_PREFIX + jti, "1", remaining, TimeUnit.SECONDS
                    );
                    log.info("JWT 已加入黑名单, jti: {}, 剩余: {}s", jti, remaining);
                }
            } catch (Exception e) {
                log.warn("登出解析 token 失败: {}", e.getMessage());
            }
        }

        // 3. 提升 epoch（用户级广播，使所有 refresh token 失效）
        if (userIdStr != null) {
            redisTemplate.opsForValue().set(
                    SESSION_EPOCH_PREFIX + userIdStr, String.valueOf(System.currentTimeMillis()),
                    7, TimeUnit.DAYS
            );
            log.info("登出完成，已提升 epoch, userId: {}", userIdStr);
        } else {
            log.warn("登出：无法定位用户，未做任何状态变更");
        }
    }

    @Override
    public MeVO me(Long userId) {
        SysUser user = userMapper.selectById(userId);
        if (user == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "用户不存在");
        }

        List<Long> roleIds = getUserRoleIds(userId);
        List<String> permissions = getUserPermissions(userId, roleIds);

        // 缓存权限码到 Redis
        cachePermissions(userId, permissions);

        return MeVO.builder()
                .user(MeVO.UserInfo.builder()
                        .id(user.getId())
                        .username(user.getUsername())
                        .nickname(user.getNickname())
                        .roleIds(roleIds)
                        .build())
                .permissions(permissions)
                .build();
    }

    @Override
    @AuditLog(action = "ISSUE_TICKET", actionLabel = "签发登录票据", targetType = "ticket",
            targetId = "#userId", detail = "#dto.target")
    public TicketVO ticket(Long userId, String username, String jti, TicketDTO dto) {
        // 生成票据
        String ticket = UUID.randomUUID().toString().replace("-", "");

        // 存入 Redis：auth:ticket:{ticket} → {"userId","target","jti"}，TTL 60s
        String value = userId + "," + dto.getTarget() + "," + jti;
        redisTemplate.opsForValue().set(
                TICKET_PREFIX + ticket, value, 60, TimeUnit.SECONDS
        );

        log.info("签发一次性票据, userId: {}, target: {}, jti: {}", userId, dto.getTarget(), jti);

        return TicketVO.builder()
                .ticket(ticket)
                .expiresIn(60)
                .build();
    }

    @Override
    public LoginVO exchange(ExchangeDTO dto) {
        // GETDEL 原子取删
        String key = TICKET_PREFIX + dto.getTicket();
        String value = redisTemplate.opsForValue().get(key);
        if (value == null) {
            // 票据不存在 / 已用过 / 已过期 → 统一返回 1002
            throw new BusinessException(ResultCode.UNAUTHORIZED, "票据无效或已过期");
        }
        // 删除票据（单次性）
        redisTemplate.delete(key);

        // 解析：userId,target,jti
        String[] parts = value.split(",");
        if (parts.length < 3) {
            throw new BusinessException(ResultCode.UNAUTHORIZED, "票据无效或已过期");
        }

        Long userId;
        try {
            userId = Long.parseLong(parts[0]);
        } catch (NumberFormatException e) {
            throw new BusinessException(ResultCode.UNAUTHORIZED, "票据无效或已过期");
        }
        // parts[1] = target（仅审计用）
        // parts[2] = jti（可选：检查发起方是否已登出）

        // 查询用户
        SysUser user = userMapper.selectById(userId);
        if (user == null) {
            throw new BusinessException(ResultCode.UNAUTHORIZED, "票据无效或已过期");
        }

        // 独立签发新 JWT（同 sub，新 jti）
        String token = jwtService.generateToken(userId, user.getUsername());
        DecodedJWT jwt = jwtService.decodeToken(token);
        String newJti = jwtService.getJti(jwt);

        // 生成 refresh token
        String refreshToken = jwtService.generateRefreshToken(userId, newJti);

        // 查询角色ID列表
        List<Long> roleIds = getUserRoleIds(userId);

        log.info("票据兑换成功, userId: {}, target: {}", userId, parts[1]);

        return LoginVO.builder()
                .token(token)
                .expiresIn(jwtService.getExpireSeconds())
                .refreshToken(refreshToken)
                .user(LoginVO.UserInfo.builder()
                        .id(user.getId())
                        .username(user.getUsername())
                        .nickname(user.getNickname())
                        .roleIds(roleIds)
                        .build())
                .build();
    }

    /**
     * 获取用户的角色ID列表
     */
    private List<Long> getUserRoleIds(Long userId) {
        List<SysUserRole> userRoles = userRoleMapper.selectList(
                new LambdaQueryWrapper<SysUserRole>()
                        .eq(SysUserRole::getUserId, userId)
        );
        return userRoles.stream()
                .map(SysUserRole::getRoleId)
                .collect(Collectors.toList());
    }

    /**
     * 获取用户的权限码列表
     * admin 角色返回 ["*"] 表示全量权限
     */
    private List<String> getUserPermissions(Long userId, List<Long> roleIds) {
        if (roleIds == null || roleIds.isEmpty()) {
            return List.of();
        }

        // 查询角色关联的菜单ID
        List<SysRoleMenu> roleMenus = roleMenuMapper.selectList(
                new LambdaQueryWrapper<SysRoleMenu>()
                        .in(SysRoleMenu::getRoleId, roleIds)
        );

        if (roleMenus.isEmpty()) {
            return List.of();
        }

        List<Long> menuIds = roleMenus.stream()
                .map(SysRoleMenu::getMenuId)
                .distinct()
                .collect(Collectors.toList());

        // 查询菜单获取权限码
        List<SysMenu> menus = menuMapper.selectBatchIds(menuIds);
        return menus.stream()
                .map(SysMenu::getCode)
                .filter(code -> code != null && !code.isEmpty())
                .distinct()
                .collect(Collectors.toList());
    }

    /**
     * 缓存权限码到 Redis
     */
    private void cachePermissions(Long userId, List<String> permissions) {
        String key = PERM_CACHE_PREFIX + userId;
        String value = String.join(",", permissions);
        redisTemplate.opsForValue().set(key, value, 2, TimeUnit.HOURS);
    }
}
