package com.free.page.controller;

import com.free.common.core.PageResult;
import com.free.common.core.R;
import com.free.common.dto.IdDTO;
import com.free.common.security.UserContext;
import com.free.page.model.dto.PageActionDTO;
import com.free.page.model.dto.PageCopyDTO;
import com.free.page.model.dto.PageCreateDTO;
import com.free.page.model.dto.PageListDTO;
import com.free.page.model.dto.PageModuleDTO;
import com.free.page.model.dto.PageRollbackDTO;
import com.free.page.model.dto.PageTemplateDTO;
import com.free.page.model.dto.PageUpdateDTO;
import com.free.page.model.dto.PageVersionsDTO;
import com.free.page.model.vo.PageBootstrapVO;
import com.free.page.model.vo.PageMetaVO;
import com.free.page.model.vo.PageVersionVO;
import com.free.page.service.PageBootstrapService;
import com.free.page.service.PageService;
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

@Tag(name = "页面管理", description = "页面的创建、编辑、发布、下线、回滚、复制等全生命周期管理")
@RestController
@RequestMapping("/api/pages")
@RequiredArgsConstructor
public class PageController {

    private final PageService pageService;
    private final PageBootstrapService pageBootstrapService;

    @Operation(summary = "页面列表", description = "分页查询页面列表，支持按名称/状态筛选")
    @PostMapping("/list")
    public R<PageResult<PageMetaVO>> list(@RequestBody PageListDTO dto) {
        return R.ok(pageService.list(dto.getPage(), dto.getPageSize(), dto.getKeyword(), dto.getStatus(), dto.getDeleted()));
    }

    @Operation(summary = "新建页面", description = "创建新页面，同时初始化空 schema 文档")
    @PostMapping
    public R<PageMetaVO> create(@Valid @RequestBody PageCreateDTO dto) {
        return R.ok(pageService.create(dto));
    }

    @Operation(summary = "获取页面 Schema", description = "打开页面编辑器，返回完整的 PageSchema 工作副本")
    @GetMapping("/detail")
    public R<Map<String, Object>> getSchema(@RequestParam Long id) {
        return R.ok(pageService.getSchema(id));
    }

    @Operation(summary = "编辑器启动聚合数据",
            description = "一次返回页面、归属模块、样式集、组件配置和系统设置；非页面资源失败时降级，不阻塞首屏")
    @GetMapping("/bootstrap")
    public R<PageBootstrapVO> bootstrap(@RequestParam Long id) {
        return R.ok(pageBootstrapService.bootstrap(id));
    }

    @Operation(summary = "保存页面", description = "保存编辑器工作副本到 MongoDB，不产生版本快照")
    @PostMapping("/update")
    public R<PageMetaVO> saveSchema(@Valid @RequestBody PageUpdateDTO dto) {
        String operator = dto.getOperator() != null ? dto.getOperator() : UserContext.getUsername();
        return R.ok(pageService.saveSchema(dto.getId(), dto.getSchema(), operator));
    }

    @Operation(summary = "删除页面", description = "逻辑删除页面")
    @PostMapping("/delete")
    public R<Void> delete(@Valid @RequestBody PageActionDTO dto) {
        pageService.delete(dto.getId());
        return R.ok();
    }

    @Operation(summary = "发布页面", description = "页面状态变为已发布，版本号+1，写入版本快照")
    @PostMapping("/publish")
    public R<PageMetaVO> publish(@Valid @RequestBody PageActionDTO dto) {
        return R.ok(pageService.publish(dto.getId(), UserContext.getUsername()));
    }

    @Operation(summary = "下线页面", description = "页面状态变为已下线")
    @PostMapping("/offline")
    public R<PageMetaVO> offline(@Valid @RequestBody PageActionDTO dto) {
        return R.ok(pageService.offline(dto.getId()));
    }

    @Operation(summary = "恢复页面", description = "恢复已删除的页面")
    @PostMapping("/restore")
    public R<PageMetaVO> restore(@Valid @RequestBody PageActionDTO dto) {
        return R.ok(pageService.restore(dto.getId()));
    }

    @Operation(summary = "回滚版本", description = "从指定版本快照恢复 schema 到工作副本")
    @PostMapping("/rollback")
    public R<Map<String, Object>> rollback(@Valid @RequestBody PageRollbackDTO dto) {
        return R.ok(pageService.rollback(dto.getId(), dto.getVersion()));
    }

    @Operation(summary = "复制页面", description = "深拷贝页面及其 schema，生成新页面")
    @PostMapping("/copy")
    public R<PageMetaVO> copy(@Valid @RequestBody PageCopyDTO dto) {
        String author = dto.getAuthor() != null ? dto.getAuthor() : UserContext.getUsername();
        return R.ok(pageService.copy(dto.getId(), dto.getName(), author));
    }

    @Operation(summary = "存为模板", description = "将页面保存为可复用模板")
    @PostMapping("/template")
    public R<Map<String, Object>> saveAsTemplate(@Valid @RequestBody PageTemplateDTO dto) {
        String author = dto.getAuthor() != null ? dto.getAuthor() : UserContext.getUsername();
        return R.ok(pageService.saveAsTemplate(dto.getId(), dto.getName(), dto.getDescription(), author));
    }

    @Operation(summary = "设置模块", description = "将页面归属到指定模块")
    @PostMapping("/module")
    public R<PageMetaVO> setModule(@Valid @RequestBody PageModuleDTO dto) {
        return R.ok(pageService.setModule(dto.getId(), dto.getModuleId()));
    }

    @Operation(summary = "版本列表", description = "查询页面的历史版本记录")
    @PostMapping("/versions")
    public R<List<PageVersionVO>> versions(@Valid @RequestBody PageVersionsDTO dto) {
        return R.ok(pageService.versions(dto.getId()));
    }
}
