package com.free.page.controller;

import com.free.common.core.R;
import com.free.common.security.RequirePerm;
import com.free.page.model.dto.PageAclGrantDTO;
import com.free.page.model.dto.PageAclListDTO;
import com.free.page.model.dto.PageAclRevokeDTO;
import com.free.page.model.entity.PgPageAcl;
import com.free.page.service.PageAclService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@Tag(name = "页面权限", description = "页面级 ACL：用户/角色 + 查看/编辑/发布/删除")
@RestController
@RequestMapping("/api/pages/acl")
@RequiredArgsConstructor
public class PageAclController {

    private final PageAclService pageAclService;

    @Operation(summary = "页面权限列表")
    @RequirePerm("page:acl")
    @PostMapping("/list")
    public R<List<PgPageAcl>> list(@Valid @RequestBody PageAclListDTO dto) {
        return R.ok(pageAclService.list(dto.getPageId()));
    }

    @Operation(summary = "授予页面权限")
    @RequirePerm("page:acl")
    @PostMapping("/grant")
    public R<PgPageAcl> grant(@Valid @RequestBody PageAclGrantDTO dto) {
        return R.ok(pageAclService.grant(dto));
    }

    @Operation(summary = "撤销页面权限")
    @RequirePerm("page:acl")
    @PostMapping("/revoke")
    public R<Void> revoke(@Valid @RequestBody PageAclRevokeDTO dto) {
        pageAclService.revoke(dto.getId());
        return R.ok();
    }

    @Operation(summary = "当前用户有效权限", description = "前端用于按钮显隐；页面无 ACL 时四项都为 true")
    @GetMapping("/mine")
    public R<Map<String, Boolean>> mine(@RequestParam Long pageId) {
        return R.ok(pageAclService.effectivePermissions(pageId));
    }
}
