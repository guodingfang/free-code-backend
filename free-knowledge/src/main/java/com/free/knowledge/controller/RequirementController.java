package com.free.knowledge.controller;

import com.free.common.core.PageResult;
import com.free.common.core.R;
import com.free.knowledge.model.dto.DocumentListDTO;
import com.free.knowledge.model.vo.DocumentVO;
import com.free.knowledge.service.DocumentService;
import com.free.knowledge.service.support.KnowledgeConstants;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 需求文档入口。与文档列表同源，只强制 docType=requirement，
 * 让前端「需求库」页面不必关心底层文档模型。
 */
@Tag(name = "需求文档", description = "需求库列表，等价于 docType=requirement 的文档列表")
@RestController
@RequestMapping("/api/knowledge/requirements")
@RequiredArgsConstructor
public class RequirementController {

    private final DocumentService documentService;

    @Operation(summary = "需求列表", description = "强制 docType=requirement，其余筛选条件同文档列表")
    @PostMapping("/list")
    public R<PageResult<DocumentVO>> list(@RequestBody DocumentListDTO dto) {
        dto.setDocType(KnowledgeConstants.DOC_TYPE_REQUIREMENT);
        return R.ok(documentService.list(dto));
    }
}
