package com.free.page.service;

import com.free.page.model.dto.PageAclGrantDTO;
import com.free.page.model.entity.PgPageAcl;

import java.util.List;
import java.util.Map;

public interface PageAclService {

    List<PgPageAcl> list(Long pageId);

    PgPageAcl grant(PageAclGrantDTO dto);

    void revoke(Long id);

    void assertView(Long pageId);

    void assertEdit(Long pageId);

    void assertPublish(Long pageId);

    void assertDelete(Long pageId);

    boolean isAdmin();

    Map<String, Boolean> effectivePermissions(Long pageId);
}
