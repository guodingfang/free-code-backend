package com.free.page.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.common.security.UserContext;
import com.free.page.client.system.UserRoleClient;
import com.free.page.client.system.AuditClient;
import com.free.page.mapper.PgPageAclMapper;
import com.free.page.mapper.PgPageMapper;
import com.free.page.model.dto.PageAclGrantDTO;
import com.free.page.model.entity.PgPage;
import com.free.page.model.entity.PgPageAcl;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 页面级 ACL。
 * <p>
 * 兼容策略：页面没有任何 ACL 记录时保持原有行为（登录用户可访问）；
 * 一旦配置 ACL，只允许 owner/admin/被授权的 user/role 访问。
 * role 通过 free-system 内部接口解析，失败时按无角色处理。
 */
@Service
@RequiredArgsConstructor
public class PageAclServiceImpl implements com.free.page.service.PageAclService {

    private static final Set<String> SUBJECT_TYPES = Set.of("user", "role");
    private static final Set<String> PERMISSIONS = Set.of("view", "edit", "publish", "delete");

    private final PgPageAclMapper aclMapper;
    private final PgPageMapper pageMapper;
    private final UserRoleClient userRoleClient;
    private final AuditClient auditClient;

    public List<PgPageAcl> list(Long pageId) {
        PageAclContext context = context(pageId);
        assertOwnerOrAdmin(context);
        return aclMapper.selectList(new LambdaQueryWrapper<PgPageAcl>()
                .eq(PgPageAcl::getPageId, pageId)
                .orderByDesc(PgPageAcl::getCreatedAt));
    }

    public PgPageAcl grant(PageAclGrantDTO dto) {
        String subjectType = dto.getSubjectType() == null ? "" : dto.getSubjectType().trim().toLowerCase();
        String permission = dto.getPermission() == null ? "" : dto.getPermission().trim().toLowerCase();
        if (!SUBJECT_TYPES.contains(subjectType)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "subjectType 只能是 user / role");
        }
        if (!PERMISSIONS.contains(permission)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "permission 只能是 view / edit / publish / delete");
        }
        PageAclContext context = context(dto.getPageId());
        assertOwnerOrAdmin(context);

        PgPageAcl existing = aclMapper.selectOne(new LambdaQueryWrapper<PgPageAcl>()
                .eq(PgPageAcl::getPageId, dto.getPageId())
                .eq(PgPageAcl::getSubjectType, subjectType)
                .eq(PgPageAcl::getSubjectId, dto.getSubjectId())
                .eq(PgPageAcl::getPermission, permission));
        if (existing != null) {
            return existing;
        }
        PgPageAcl acl = new PgPageAcl();
        acl.setPageId(dto.getPageId());
        acl.setSubjectType(subjectType);
        acl.setSubjectId(dto.getSubjectId());
        acl.setPermission(permission);
        acl.setCreatedBy(UserContext.getUsername());
        aclMapper.insert(acl);
        auditClient.record("PAGE_ACL_GRANT", "授予页面权限", "page", dto.getPageId(),
                subjectType + ":" + dto.getSubjectId() + " -> " + permission);
        return acl;
    }

    public void revoke(Long id) {
        PgPageAcl acl = aclMapper.selectById(id);
        if (acl == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "权限记录不存在");
        }
        assertOwnerOrAdmin(context(acl.getPageId()));
        aclMapper.deleteById(id);
        auditClient.record("PAGE_ACL_REVOKE", "撤销页面权限", "page", acl.getPageId(),
                acl.getSubjectType() + ":" + acl.getSubjectId() + " -> " + acl.getPermission());
    }

    public void assertView(Long pageId) {
        assertPermission(pageId, "view");
    }

    public void assertEdit(Long pageId) {
        assertPermission(pageId, "edit");
    }

    public void assertPublish(Long pageId) {
        assertPermission(pageId, "publish");
    }

    public void assertDelete(Long pageId) {
        assertPermission(pageId, "delete");
    }

    public boolean isAdmin() {
        String username = UserContext.getUsername();
        return StringUtils.hasText(username) && "admin".equalsIgnoreCase(username);
    }

    /**
     * 当前用户对页面的有效权限，前端用于按钮显隐。
     * 页面没有 ACL 时保持原行为，四项都为 true。
     */
    public Map<String, Boolean> effectivePermissions(Long pageId) {
        PageAclContext context = context(pageId);
        List<PgPageAcl> acls = aclMapper.selectList(new LambdaQueryWrapper<PgPageAcl>()
                .eq(PgPageAcl::getPageId, pageId));
        Map<String, Boolean> result = new LinkedHashMap<>();
        if (acls.isEmpty() || isOwnerOrAdmin(context)) {
            result.put("view", true);
            result.put("edit", true);
            result.put("publish", true);
            result.put("delete", true);
            return result;
        }
        Set<Long> roleIds = null;
        Long userId = context.userId();
        for (PgPageAcl acl : acls) {
            if (roleIds == null && "role".equals(acl.getSubjectType())) {
                roleIds = userRoleClient.roleIds(userId);
            }
            if (!matches(acl, userId, roleIds == null ? Collections.emptySet() : roleIds)) {
                continue;
            }
            result.put("view", true);
            result.put(acl.getPermission(), true);
        }
        result.putIfAbsent("view", false);
        result.putIfAbsent("edit", false);
        result.putIfAbsent("publish", false);
        result.putIfAbsent("delete", false);
        return result;
    }

    private void assertPermission(Long pageId, String required) {
        PageAclContext context = context(pageId);
        List<PgPageAcl> acls = aclMapper.selectList(new LambdaQueryWrapper<PgPageAcl>()
                .eq(PgPageAcl::getPageId, pageId));
        if (acls.isEmpty() || isOwnerOrAdmin(context) || isAdmin(context)) {
            return;
        }
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(ResultCode.UNAUTHORIZED, "未认证");
        }
        Set<Long> roleIds = null;
        for (PgPageAcl acl : acls) {
            if (roleIds == null && "role".equals(acl.getSubjectType())) {
                roleIds = userRoleClient.roleIds(userId);
            }
            if (!matches(acl, userId, roleIds == null ? Collections.emptySet() : roleIds)) {
                continue;
            }
            if ("view".equals(required) || required.equals(acl.getPermission())) {
                return;
            }
        }
        // 资源级拒绝也是「真没权限」：重登无用，前端应提示联系管理员（1004 而非 1003）
        throw new BusinessException(ResultCode.NO_PERMISSION, "没有页面权限: " + required);
    }

    private boolean matches(PgPageAcl acl, Long userId, Set<Long> roleIds) {
        if ("user".equals(acl.getSubjectType())) {
            return userId != null && userId.equals(acl.getSubjectId());
        }
        return "role".equals(acl.getSubjectType())
                && acl.getSubjectId() != null && roleIds.contains(acl.getSubjectId());
    }

    private PageAclContext context(Long pageId) {
        PgPage page = pageMapper.selectById(pageId);
        if (page == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "页面不存在");
        }
        return new PageAclContext(page, UserContext.getUserId(), UserContext.getUsername());
    }

    private void assertOwnerOrAdmin(PageAclContext context) {
        if (!isOwnerOrAdmin(context)) {
            throw new BusinessException(ResultCode.NO_PERMISSION, "只有页面所有者或管理员可以管理权限");
        }
    }

    private boolean isOwnerOrAdmin(PageAclContext context) {
        return isAdmin(context)
                || (context.userId() != null && context.userId().equals(context.page().getAuthorId()));
    }

    private boolean isAdmin(PageAclContext context) {
        return StringUtils.hasText(context.username()) && "admin".equalsIgnoreCase(context.username());
    }

    private record PageAclContext(PgPage page, Long userId, String username) {
    }
}
