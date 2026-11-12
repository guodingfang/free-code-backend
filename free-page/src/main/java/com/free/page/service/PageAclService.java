package com.free.page.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.common.security.UserContext;
import com.free.page.mapper.PgPageAclMapper;
import com.free.page.mapper.PgPageMapper;
import com.free.page.model.dto.PageAclGrantDTO;
import com.free.page.model.entity.PgPage;
import com.free.page.model.entity.PgPageAcl;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Set;

/**
 * 页面级 ACL。
 * <p>
 * 兼容策略：页面没有任何 ACL 记录时保持原有行为（登录用户可访问）；
 * 一旦配置 ACL，只允许 owner/admin/被授权的 user 访问。
 * role 记录会保存，但当前 free-page 没有用户角色上下文，暂不参与判定。
 */
@Service
@RequiredArgsConstructor
public class PageAclService {

    private static final Set<String> SUBJECT_TYPES = Set.of("user", "role");
    private static final Set<String> PERMISSIONS = Set.of("view", "edit", "publish", "delete");

    private final PgPageAclMapper aclMapper;
    private final PgPageMapper pageMapper;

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
        return acl;
    }

    public void revoke(Long id) {
        PgPageAcl acl = aclMapper.selectById(id);
        if (acl == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "权限记录不存在");
        }
        assertOwnerOrAdmin(context(acl.getPageId()));
        aclMapper.deleteById(id);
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
        for (PgPageAcl acl : acls) {
            if (!"user".equals(acl.getSubjectType()) || !userId.equals(acl.getSubjectId())) {
                continue;
            }
            if ("view".equals(required) || required.equals(acl.getPermission())) {
                return;
            }
        }
        throw new BusinessException(ResultCode.FORBIDDEN, "没有页面权限: " + required);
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
            throw new BusinessException(ResultCode.FORBIDDEN, "只有页面所有者或管理员可以管理权限");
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
