package com.free.knowledge.service;

import com.free.common.security.UserContext;
import com.free.knowledge.client.system.AuditClient;
import com.free.knowledge.service.impl.DocumentAclServiceImpl;
import com.free.knowledge.client.system.UserRoleClient;
import com.free.knowledge.mapper.RqDocumentAclMapper;
import com.free.knowledge.mapper.RqDocumentMapper;
import com.free.knowledge.model.entity.RqDocument;
import com.free.knowledge.model.entity.RqDocumentAcl;
import com.free.knowledge.service.support.KnowledgeConstants;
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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DocumentAclServiceTest {

    @Mock private RqDocumentMapper documentMapper;
    @Mock private RqDocumentAclMapper aclMapper;
    @Mock private UserRoleClient userRoleClient;
    @Mock private AuditClient auditClient;

    private DocumentAclService service;

    @BeforeEach
    void setUp() {
        service = new DocumentAclServiceImpl(documentMapper, aclMapper, userRoleClient, auditClient);
        UserContext.set(2L, "user2");
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void noAclInternalIsReadableButConfidentialIsNot() {
        when(aclMapper.selectList(any())).thenReturn(List.of());

        assertThat(service.canRead(document("internal"))).isTrue();
        assertThat(service.canRead(document("confidential"))).isFalse();
    }

    @Test
    void userGrantAllowsRead() {
        when(aclMapper.selectList(any())).thenReturn(List.of(acl("user", 2L, "view")));

        assertThat(service.canRead(document("internal"))).isTrue();
    }

    @Test
    void roleGrantAllowsReadAndEditImpliesView() {
        when(aclMapper.selectList(any())).thenReturn(List.of(acl("role", 1L, "edit")));
        when(userRoleClient.roleIds(2L)).thenReturn(Set.of(1L));

        RqDocument document = document("internal");
        assertThat(service.canRead(document)).isTrue();
        assertThat(service.canEdit(document)).isTrue();
    }

    @Test
    void batchAclMapAvoidsPerDocumentQuery() {
        RqDocumentAcl first = acl("user", 2L, "view");
        first.setDocumentId(10L);
        RqDocumentAcl second = acl("role", 1L, "view");
        second.setDocumentId(11L);
        when(aclMapper.selectList(any())).thenReturn(List.of(first, second));

        Map<Long, List<RqDocumentAcl>> result = service.aclsByDocumentIds(List.of(10L, 11L));

        assertThat(result).containsKeys(10L, 11L);
        assertThat(result.get(10L)).hasSize(1);
    }

    private RqDocument document(String sensitivity) {
        RqDocument document = new RqDocument();
        document.setId(10L);
        document.setSensitivity(sensitivity);
        document.setOwnerId(99L);
        return document;
    }

    private RqDocumentAcl acl(String subjectType, Long subjectId, String permission) {
        RqDocumentAcl acl = new RqDocumentAcl();
        acl.setDocumentId(10L);
        acl.setSubjectType(subjectType);
        acl.setSubjectId(subjectId);
        acl.setPermission(permission);
        return acl;
    }
}
