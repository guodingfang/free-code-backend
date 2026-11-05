package com.free.system.convert;

import com.free.system.model.entity.SysUser;
import com.free.system.model.vo.LoginVO;
import com.free.system.model.vo.MeVO;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AuthConverterTest {

    private final AuthConverter converter = Mappers.getMapper(AuthConverter.class);

    @Test
    void loginUserInfoCarriesIdentityAndRoles() {
        LoginVO.UserInfo info = converter.toLoginUserInfo(user(), List.of(1L, 2L));

        assertThat(info.getId()).isEqualTo(42L);
        assertThat(info.getUsername()).isEqualTo("admin");
        assertThat(info.getNickname()).isEqualTo("管理员");
        assertThat(info.getRoleIds()).containsExactly(1L, 2L);
    }

    @Test
    void meUserInfoUsesSameProjection() {
        MeVO.UserInfo info = converter.toMeUserInfo(user(), List.of(3L));

        assertThat(info.getId()).isEqualTo(42L);
        assertThat(info.getUsername()).isEqualTo("admin");
        assertThat(info.getRoleIds()).containsExactly(3L);
    }

    private SysUser user() {
        SysUser user = new SysUser();
        user.setId(42L);
        user.setUsername("admin");
        user.setNickname("管理员");
        user.setPassword("hashed");
        return user;
    }
}
