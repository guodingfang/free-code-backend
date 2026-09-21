package com.free.system.service;

import com.free.system.model.dto.ExchangeDTO;
import com.free.system.model.dto.LoginDTO;
import com.free.system.model.dto.TicketDTO;
import com.free.system.model.vo.LoginVO;
import com.free.system.model.vo.MeVO;
import com.free.system.model.vo.RefreshVO;
import com.free.system.model.vo.TicketVO;

public interface AuthService {

    /**
     * 登录（返回 token + refreshToken + user）
     */
    LoginVO login(LoginDTO dto);

    /**
     * 刷新令牌（旋转 refreshToken）
     */
    RefreshVO refresh(String refreshToken);

    /**
     * 登出（jti 入黑名单 + 提升 epoch + 删除 refreshToken）
     */
    void logout(String token, String refreshToken);

    /**
     * 获取当前用户信息 + 权限码
     */
    MeVO me(Long userId);

    /**
     * 签发跨应用一次性票据
     */
    TicketVO ticket(Long userId, String username, String jti, TicketDTO dto);

    /**
     * 票据兑换 token
     */
    LoginVO exchange(ExchangeDTO dto);
}
