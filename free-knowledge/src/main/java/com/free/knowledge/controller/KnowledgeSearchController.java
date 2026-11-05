package com.free.knowledge.controller;

import com.free.common.core.R;
import com.free.knowledge.model.dto.KnowledgeSearchDTO;
import com.free.knowledge.model.vo.SearchResultVO;
import com.free.knowledge.service.SearchService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "知识检索", description = "基于 MySQL ngram FULLTEXT 的需求关键词检索")
@RestController
@RequestMapping("/api/knowledge")
@RequiredArgsConstructor
public class KnowledgeSearchController {

    private final SearchService searchService;

    @Operation(summary = "关键词检索",
            description = "检索当前版本的文档切块。默认只搜 active 文档并排除 confidential；"
                    + "filters 支持 moduleId / pageId / metricCodes / sensitivity / status / chunkTypes / "
                    + "docType / tags / ownerId；page/pageSize 分页（pageSize 上限 50，topK 作为旧参数兼容），"
                    + "返回 list + total + fallback + highlights")
    @PostMapping("/search")
    public R<SearchResultVO> search(@Valid @RequestBody KnowledgeSearchDTO dto) {
        return R.ok(searchService.search(dto));
    }
}
