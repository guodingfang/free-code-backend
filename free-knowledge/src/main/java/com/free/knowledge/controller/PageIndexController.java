package com.free.knowledge.controller;

import com.free.common.core.R;
import com.free.common.security.RequirePerm;
import com.free.common.security.UserContext;
import com.free.knowledge.model.dto.PageIndexListDTO;
import com.free.knowledge.model.dto.PageIndexRebuildDTO;
import com.free.knowledge.service.PageIndexService;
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

@Tag(name = "页面知识索引", description = "从 PageSchema 派生的页面逻辑摘要，供检索与 AI 规划使用")
@RestController
@RequestMapping("/api/knowledge/page-index")
@RequiredArgsConstructor
public class PageIndexController {

    private final PageIndexService pageIndexService;

    @Operation(summary = "页面索引列表", description = "按页面名称 / 摘要关键词、模块过滤；分页参数在请求体")
    @PostMapping("/list")
    public R<?> list(@RequestBody PageIndexListDTO dto) {
        return R.ok(pageIndexService.list(dto));
    }

    @Operation(summary = "页面索引详情", description = "按 pageId 查询；未建索引返回 1100")
    @GetMapping("/detail")
    public R<?> detail(@RequestParam Long pageId) {
        return R.ok(pageIndexService.detail(pageId));
    }

    @Operation(summary = "重建页面索引",
            description = "传 schema 时直接使用（发布回调 / 前端推送）；否则按 env 从 free-page 的 "
                    + "GET /api/pages/published 拉取。schemaHash 未变化时直接返回 changed=false，"
                    + "force=true 可强制重建")
    @RequirePerm("knowledge:ops:manage")
    @PostMapping("/rebuild")
    public R<?> rebuild(@Valid @RequestBody PageIndexRebuildDTO dto) {
        return R.ok(pageIndexService.rebuild(dto, UserContext.getUserId(), UserContext.getUsername()));
    }
}
