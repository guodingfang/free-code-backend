package com.free.knowledge.controller;

import com.free.common.core.R;
import com.free.common.security.RequirePerm;
import com.free.knowledge.model.dto.DocumentAclGrantDTO;
import com.free.knowledge.model.dto.DocumentAclListDTO;
import com.free.knowledge.model.dto.DocumentAclRevokeDTO;
import com.free.knowledge.model.entity.RqDocumentAcl;
import com.free.knowledge.service.DocumentAclService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "知识文档权限", description = "文档 ACL：用户/角色 + view/edit；密级在文档读取时校验")
@RestController
@RequestMapping("/api/knowledge/documents/acl")
@RequiredArgsConstructor
public class DocumentAclController {

    private final DocumentAclService documentAclService;

    @Operation(summary = "文档权限列表")
    @RequirePerm("knowledge:doc:acl")
    @PostMapping("/list")
    public R<List<RqDocumentAcl>> list(@Valid @RequestBody DocumentAclListDTO dto) {
        return R.ok(documentAclService.list(dto.getDocumentId()));
    }

    @Operation(summary = "授予文档权限")
    @RequirePerm("knowledge:doc:acl")
    @PostMapping("/grant")
    public R<RqDocumentAcl> grant(@Valid @RequestBody DocumentAclGrantDTO dto) {
        return R.ok(documentAclService.grant(dto));
    }

    @Operation(summary = "撤销文档权限")
    @RequirePerm("knowledge:doc:acl")
    @PostMapping("/revoke")
    public R<Void> revoke(@Valid @RequestBody DocumentAclRevokeDTO dto) {
        documentAclService.revoke(dto.getId());
        return R.ok();
    }
}
