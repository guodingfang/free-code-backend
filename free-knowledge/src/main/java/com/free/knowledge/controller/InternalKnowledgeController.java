package com.free.knowledge.controller;

import com.free.common.core.R;
import com.free.knowledge.model.dto.PageIndexRebuildDTO;
import com.free.knowledge.service.PageIndexService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 服务间内部接口。网关不路由 /internal/**；调用方必须带 X-Internal-Token。
 * <p>
 * free-page 发布 / 部署后回调这里重建页面索引，失败只告警（fail-open），不影响发布主流程。
 */
@Tag(name = "内部接口", description = "仅供服务间调用，需 X-Internal-Token")
@RestController
@RequestMapping("/internal/knowledge")
@RequiredArgsConstructor
public class InternalKnowledgeController {

    private final PageIndexService pageIndexService;

    @Operation(summary = "重建页面索引（内部）",
            description = "建议由 free-page 发布回调直接推送 schema；也支持只传 pageId 由本服务回查")
    @PostMapping("/pages/index")
    public R<?> indexPage(@Valid @RequestBody PageIndexRebuildDTO dto) {
        return R.ok(pageIndexService.rebuild(dto, null, null));
    }
}
