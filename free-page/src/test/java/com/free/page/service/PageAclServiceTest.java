package com.free.page.service;

import com.free.common.exception.BusinessException;
import com.free.common.security.UserContext;
import com.free.page.client.system.AuditClient;
import com.free.page.service.impl.PageAclServiceImpl;
import com.free.page.client.system.UserRoleClient;
import com.free.page.mapper.PgPageAclMapper;
import com.free.page.mapper.PgPageMapper;
import com.free.page.model.dto.PageAclGrantDTO;
import com.free.page.model.entity.PgPage;
import com.free.page.model.entity.PgPageAcl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PageAclServiceTest {

    @Mock private PgPageAclMapper aclMapper;
    @Mock private PgPageMapper pageMapper;
    @Mock private UserRoleClient userRoleClient;
    @Mock private AuditClient auditClient;

    private PageAclService service;

    @BeforeEach
    void setUp() {
        service = new PageAclServiceImpl(aclMapper, pageMapper, userRoleClient, auditClient);
        lenient().when(pageMapper.selectById(10L)).thenReturn(page(99L));
        UserContext.set(2L, "user2");    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void noAclKeepsOriginalBehavior() {
        when(aclMapper.selectList(any())).thenReturn(List.of());

        service.assertView(10L);
        service.assertEdit(10L);
        service.assertPublish(10L);
        service.assertDelete(10L);
        assertThat(service.effectivePermissions(10L))
                .containsEntry("view", true)
                .containsEntry("edit", true)
                .containsEntry("publish", true)
                .containsEntry("delete", true);
    }

    @Test
    void userGrantOnlyAllowsItsPermission() {
        when(aclMapper.selectList(any())).thenReturn(List.of(acl("user", 2L, "view")));

        service.assertView(10L);
        assertThatThrownBy(() -> service.assertEdit(10L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("edit");
    }

    @Test
    void roleGrantAllowsMatchingRoleAndEffectivePermissions() {
        when(aclMapper.selectList(any())).thenReturn(List.of(acl("role", 1L, "publish")));
        when(userRoleClient.roleIds(2L)).thenReturn(Set.of(1L));

        service.assertPublish(10L);
        assertThatThrownBy(() -> service.assertDelete(10L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("delete");
        Map<String, Boolean> permissions = service.effectivePermissions(10L);
        assertThat(permissions).containsEntry("view", true).containsEntry("publish", true)
                .containsEntry("delete", false);
    }

    @Test
    void ownerAndAdminBypassAcl() {
        when(aclMapper.selectList(any())).thenReturn(List.of(acl("user", 9L, "view")));
        when(pageMapper.selectById(10L)).thenReturn(page(2L));
        service.assertDelete(10L);

        UserContext.set(3L, "admin");
        service.assertDelete(10L);
    }

    @Test
    void grantRejectsInvalidPermissionBeforeTouchingPage() {
        PageAclGrantDTO dto = new PageAclGrantDTO();
        dto.setPageId(10L);
        dto.setSubjectType("user");
        dto.setSubjectId(2L);
        dto.setPermission("owner");

        assertThatThrownBy(() -> service.grant(dto))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("permission");
        verify(aclMapper, never()).insert(any());
    }

    private PgPage page(Long authorId) {
        PgPage page = new PgPage();
        page.setId(10L);
        page.setAuthorId(authorId);
        return page;
    }

    private PgPageAcl acl(String subjectType, Long subjectId, String permission) {
        PgPageAcl acl = new PgPageAcl();
        acl.setPageId(10L);
        acl.setSubjectType(subjectType);
        acl.setSubjectId(subjectId);
        acl.setPermission(permission);
        return acl;
    }
}
