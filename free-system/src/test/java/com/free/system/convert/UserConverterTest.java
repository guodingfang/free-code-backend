package com.free.system.convert;

import com.free.system.model.entity.SysUser;
import com.free.system.model.vo.UserNameVO;
import com.free.system.model.vo.UserVO;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

import static org.assertj.core.api.Assertions.assertThat;

class UserConverterTest {

    private final UserConverter converter = Mappers.getMapper(UserConverter.class);

    @Test
    void toVOStringifiesIdAndLeavesRoleIdsToService() {
        SysUser user = new SysUser();
        user.setId(42L);
        user.setUsername("admin");
        user.setNickname("管理员");
        user.setStatus(1);
        user.setPassword("hashed");

        UserVO vo = converter.toVO(user);

        assertThat(vo.getId()).isEqualTo("42");
        assertThat(vo.getUsername()).isEqualTo("admin");
        assertThat(vo.getNickname()).isEqualTo("管理员");
        assertThat(vo.getStatus()).isEqualTo(1);
        // 角色列表由 service 回填，映射层不查库
        assertThat(vo.getRoleIds()).isNull();
    }

    @Test
    void toNameVOOnlyCarriesDisplayFields() {
        SysUser user = new SysUser();
        user.setId(43L);
        user.setUsername("zhangsan");
        user.setNickname("张三");

        UserNameVO vo = converter.toNameVO(user);

        assertThat(vo.getId()).isEqualTo("43");
        assertThat(vo.getUsername()).isEqualTo("zhangsan");
        assertThat(vo.getNickname()).isEqualTo("张三");
    }
}
