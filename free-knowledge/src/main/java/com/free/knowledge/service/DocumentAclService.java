package com.free.knowledge.service;

import com.free.knowledge.model.dto.DocumentAclGrantDTO;
import com.free.knowledge.model.entity.RqDocument;
import com.free.knowledge.model.entity.RqDocumentAcl;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

public interface DocumentAclService {

    List<RqDocumentAcl> list(Long documentId);

    RqDocumentAcl grant(DocumentAclGrantDTO dto);

    void revoke(Long id);

    boolean canRead(RqDocument document);

    boolean canRead(RqDocument document, Map<Long, List<RqDocumentAcl>> aclsByDocument,
                    Set<Long> roleIds);

    boolean canEdit(RqDocument document);

    void assertRead(Long documentId);

    void assertEdit(Long documentId);

    Map<Long, List<RqDocumentAcl>> aclsByDocumentIds(Collection<Long> documentIds);

    boolean isAdmin();

    List<Long> currentRoleIds();
}
