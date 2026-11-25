package com.free.knowledge.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.common.security.UserContext;
import com.free.knowledge.client.system.AuditClient;
import com.free.knowledge.client.system.UserRoleClient;
import com.free.knowledge.mapper.RqDocumentAclMapper;
import com.free.knowledge.mapper.RqDocumentMapper;
import com.free.knowledge.model.dto.DocumentAclGrantDTO;
import com.free.knowledge.model.entity.RqDocument;
import com.free.knowledge.model.entity.RqDocumentAcl;
import com.free.knowledge.service.support.KnowledgeConstants;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 知识文档 ACL 与密级。
 * <p>
 * 兼容策略：
 * - 没有 ACL 的文档：public/internal 登录用户可读，confidential 仅 owner/admin；
 * - 一旦配置 ACL：只允许 owner/admin 和被授权的 user/role 读写；
 * - role 通过 free-system 内部接口解析，失败时按无角色处理。
 */
@Service
@RequiredArgsConstructor
public class DocumentAclServiceImpl implements com.free.knowledge.service.DocumentAclService {

    private static final Set<String> SUBJECT_TYPES = Set.of("user", "role");
    private static final Set<String> PERMISSIONS = Set.of("view", "edit");

    private final RqDocumentMapper documentMapper;
    private final RqDocumentAclMapper aclMapper;
    private final UserRoleClient userRoleClient;
    private final AuditClient auditClient;

    public List<RqDocumentAcl> list(Long documentId) {
        RqDocument document = document(documentId);
        assertManage(document);
        return aclMapper.selectList(new LambdaQueryWrapper<RqDocumentAcl>()
                .eq(RqDocumentAcl::getDocumentId, documentId)
                .orderByDesc(RqDocumentAcl::getCreatedAt));
    }

    public RqDocumentAcl grant(DocumentAclGrantDTO dto) {
        String subjectType = dto.getSubjectType() == null ? "" : dto.getSubjectType().trim().toLowerCase();
        String permission = dto.getPermission() == null ? "" : dto.getPermission().trim().toLowerCase();
        if (!SUBJECT_TYPES.contains(subjectType)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "subjectType 只能是 user / role");
        }
        if (!PERMISSIONS.contains(permission)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "permission 只能是 view / edit");
        }
        RqDocument document = document(dto.getDocumentId());
        assertManage(document);
        RqDocumentAcl existing = aclMapper.selectOne(new LambdaQueryWrapper<RqDocumentAcl>()
                .eq(RqDocumentAcl::getDocumentId, dto.getDocumentId())
                .eq(RqDocumentAcl::getSubjectType, subjectType)
                .eq(RqDocumentAcl::getSubjectId, dto.getSubjectId())
                .eq(RqDocumentAcl::getPermission, permission));
        if (existing != null) {
            return existing;
        }
        RqDocumentAcl acl = new RqDocumentAcl();
        acl.setDocumentId(dto.getDocumentId());
        acl.setSubjectType(subjectType);
        acl.setSubjectId(dto.getSubjectId());
        acl.setPermission(permission);
        acl.setCreatedBy(UserContext.getUsername());
        aclMapper.insert(acl);
        auditClient.record("DOCUMENT_ACL_GRANT", "授予文档权限", "document",
                dto.getDocumentId(), subjectType + ":" + dto.getSubjectId() + " -> " + permission);
        return acl;
    }

    public void revoke(Long id) {
        RqDocumentAcl acl = aclMapper.selectById(id);
        if (acl == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "权限记录不存在");
        }
        assertManage(document(acl.getDocumentId()));
        aclMapper.deleteById(id);
        auditClient.record("DOCUMENT_ACL_REVOKE", "撤销文档权限", "document",
                acl.getDocumentId(), acl.getSubjectType() + ":" + acl.getSubjectId()
                        + " -> " + acl.getPermission());
    }

    public boolean canRead(RqDocument document) {
        return canAccess(document, "view", null, null);
    }

    public boolean canRead(RqDocument document, Map<Long, List<RqDocumentAcl>> aclsByDocument,
                           Set<Long> roleIds) {
        return canAccess(document, "view", aclsByDocument, roleIds);
    }

    public boolean canEdit(RqDocument document) {
        return canAccess(document, "edit", null, null);
    }

    /**
     * 批量加载 ACL，供列表/检索回表时避免逐文档查询。
     */
    public Map<Long, List<RqDocumentAcl>> aclsByDocumentIds(Collection<Long> documentIds) {
        if (documentIds == null || documentIds.isEmpty()) {
            return Map.of();
        }
        List<RqDocumentAcl> rows = aclMapper.selectList(new LambdaQueryWrapper<RqDocumentAcl>()
                .in(RqDocumentAcl::getDocumentId, documentIds));
        return rows.stream().collect(Collectors.groupingBy(RqDocumentAcl::getDocumentId));
    }

    public void assertRead(Long documentId) {
        if (!canRead(document(documentId))) {
            throw new BusinessException(ResultCode.NO_PERMISSION, "没有文档权限: view");
        }
    }

    public void assertEdit(Long documentId) {
        if (!canEdit(document(documentId))) {
            throw new BusinessException(ResultCode.NO_PERMISSION, "没有文档权限: edit");
        }
    }

    private boolean canAccess(RqDocument document, String required,
                              Map<Long, List<RqDocumentAcl>> aclsByDocument,
                              Set<Long> roleIds) {
        if (document == null) {
            return false;
        }
        if (isAdmin()) {
            return true;
        }
        Long userId = UserContext.getUserId();
        if (userId != null && userId.equals(document.getOwnerId())) {
            return true;
        }
        List<RqDocumentAcl> acls = aclsByDocument == null
                ? aclMapper.selectList(new LambdaQueryWrapper<RqDocumentAcl>()
                        .eq(RqDocumentAcl::getDocumentId, document.getId()))
                : aclsByDocument.getOrDefault(document.getId(), List.of());
        if (acls.isEmpty()) {
            return !KnowledgeConstants.SENSITIVITY_CONFIDENTIAL.equals(document.getSensitivity());
        }
        if (userId == null) {
            return false;
        }
        Set<Long> effectiveRoles = roleIds == null ? userRoleClient.roleIds(userId) : roleIds;
        for (RqDocumentAcl acl : acls) {
            boolean subjectMatches = "user".equals(acl.getSubjectType())
                    ? userId.equals(acl.getSubjectId())
                    : "role".equals(acl.getSubjectType()) && effectiveRoles.contains(acl.getSubjectId());
            if (subjectMatches && (required.equals(acl.getPermission())
                    || ("view".equals(required) && "edit".equals(acl.getPermission())))) {
                return true;
            }
        }
        return false;
    }

    private void assertManage(RqDocument document) {
        if (isAdmin() || (document.getOwnerId() != null
                && document.getOwnerId().equals(UserContext.getUserId()))) {
            return;
        }
        throw new BusinessException(ResultCode.NO_PERMISSION, "只有文档所有者或管理员可以管理权限");
    }

    public boolean isAdmin() {
        String username = UserContext.getUsername();
        return StringUtils.hasText(username) && "admin".equalsIgnoreCase(username);
    }

    public List<Long> currentRoleIds() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            return List.of();
        }
        return List.copyOf(userRoleClient.roleIds(userId));
    }

    private RqDocument document(Long id) {
        RqDocument document = documentMapper.selectById(id);
        if (document == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "文档不存在");
        }
        return document;
    }
}
