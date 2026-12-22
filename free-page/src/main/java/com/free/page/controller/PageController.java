package com.free.page.controller;

import com.free.common.constant.ResultCode;
import com.free.common.core.PageResult;
import com.free.common.core.R;
import com.free.common.exception.BusinessException;
import com.free.common.security.RequirePerm;
import com.free.common.security.UserContext;
import com.free.page.model.dto.PageActionDTO;
import com.free.page.model.dto.PageCopyDTO;
import com.free.page.model.dto.PageCreateDTO;
import com.free.page.model.dto.PageDeployDTO;
import com.free.page.model.dto.PageListDTO;
import com.free.page.model.dto.PageModuleDTO;
import com.free.page.model.dto.PagePathDTO;
import com.free.page.model.dto.PageRollbackDTO;
import com.free.page.model.dto.PageTemplateDTO;
import com.free.page.model.dto.PageUpdateDTO;
import com.free.page.model.dto.PageVersionsDTO;
import com.free.page.model.vo.PageBootstrapVO;
import com.free.page.model.vo.PageEnvVO;
import com.free.page.model.vo.PageMetaVO;
import com.free.page.model.vo.PageVersionVO;
import com.free.page.model.vo.PublishedMenuVO;
import com.free.page.model.vo.PublishedPageVO;
import com.free.page.service.PageBootstrapService;
import com.free.page.service.PageAclService;
import com.free.page.service.PagePublicMenuService;
import com.free.page.service.PagePublicService;
import com.free.page.service.PageService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.util.StringUtils;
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
    private final PagePublicService pagePublicService;
    private final PagePublicMenuService pagePublicMenuService;
    private final PageAclService pageAclService;

    @Operation(summary = "页面列表", description = "分页查询页面列表，支持按名称/状态/模块/访问路径筛选")
    @PostMapping("/list")
    public R<PageResult<PageMetaVO>> list(@RequestBody PageListDTO dto) {
        return R.ok(pageService.list(dto.getPage(), dto.getPageSize(), dto.getKeyword(),
                dto.getStatus(), dto.getModuleId(), dto.getPath(), dto.getDeleted()));
    }

    @Operation(summary = "新建页面", description = "创建新页面，同时初始化空 schema 文档")
    @RequirePerm("page:create")
    @PostMapping("/create")
    public R<PageMetaVO> create(@Valid @RequestBody PageCreateDTO dto) {
        // 新建页面必须归属模块：前端一次传 moduleId，避免「先建页面再 POST /pages/module」
        // 第二步失败时留下无模块页面。内部路径（模板创建 / 评测烟测）不走这个入口，保持旧行为。
        if (dto.getModuleId() == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "moduleId 不能为空");
        }
        return R.ok(pageService.create(dto, UserContext.getUserId(), UserContext.getUsername()));
    }

    @Operation(summary = "获取页面 Schema", description = "打开页面编辑器，返回完整的 PageSchema 工作副本")
    @GetMapping("/detail")
    public R<Map<String, Object>> getSchema(@RequestParam Long id) {
        pageAclService.assertView(id);
        return R.ok(pageService.getSchema(id));
    }

    @Operation(summary = "编辑器启动聚合数据",
            description = "一次返回页面、归属模块、样式集、组件配置和系统设置；非页面资源失败时降级，不阻塞首屏")
    @GetMapping("/bootstrap")
    public R<PageBootstrapVO> bootstrap(@RequestParam Long id) {
        pageAclService.assertView(id);
        return R.ok(pageBootstrapService.bootstrap(id));
    }

    @Operation(summary = "读取页面（聚合）",
            description = "按环境读取页面内容，同时返回页面所属模块的样式集、字典、变量、数据源。"
                    + "两种寻址方式二选一：id（pageId），或 moduleSlug + path（模块 URL 段 + 访问路径）。"
                    + "env 缺省 prod，支持 dev / test / pre / prod：dev 始终返回工作副本（未发布也可读）；"
                    + "test / pre / prod 只读发布快照，要求该环境已部署，未部署或快照缺失返回 1100。"
                    + "按路径寻址时：模块 slug 不存在返回 1404，该路径没有页面返回 1405。")
    @SecurityRequirements
    @GetMapping("/published")
    public R<PublishedPageVO> published(@RequestParam(required = false) Long id,
                                        @RequestParam(required = false) String moduleSlug,
                                        @RequestParam(required = false) String path,
                                        @RequestParam(required = false) String env) {
        if (id != null) {
            return R.ok(pagePublicService.published(id, env));
        }
        if (!StringUtils.hasText(moduleSlug) || !StringUtils.hasText(path)) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "必须提供 id，或同时提供 moduleSlug 与 path");
        }
        return R.ok(pagePublicService.publishedByPath(moduleSlug, path, env));
    }

    @Operation(summary = "模块页面菜单",
            description = "渲染器父应用左侧菜单：只返回页面 id / name / path / microAppEnabled，不含任何页面内容。"
                    + "env 缺省 prod；prod 为已部署页面（匿名），dev 为工作副本（未发布也算），"
                    + "test / pre 为对应环境有部署指针的页面；dev / test / pre 需登录。"
                    + "模块不存在返回 1404；moduleSlug 缺失返回 1001。")
    @SecurityRequirements
    @GetMapping("/published/menu")
    public R<PublishedMenuVO> publishedMenu(@RequestParam(required = false) String moduleSlug,
                                            @RequestParam(required = false) String env) {
        return R.ok(pagePublicMenuService.menu(moduleSlug, env));
    }

    @Operation(summary = "设置页面访问路径",
            description = "设置 / 清空页面的访问路径（/<模块slug>/<路径>）。"
                    + "未归属模块返回 1406；同模块内路径重复返回 1407；传空串表示清空。"
                    + "保存页面时若 schema.config.props.path 存在也会走同一套校验。")
    @RequirePerm("page:update")
    @PostMapping("/path")
    public R<PageMetaVO> setPath(@Valid @RequestBody PagePathDTO dto) {
        pageAclService.assertEdit(dto.getId());
        return R.ok(pageService.setPath(dto.getId(), dto.getPath()));
    }

    @Operation(summary = "保存页面", description = "保存编辑器工作副本到 MongoDB，不产生版本快照")
    @RequirePerm("page:update")
    @PostMapping("/update")
    public R<PageMetaVO> saveSchema(@Valid @RequestBody PageUpdateDTO dto) {
        pageAclService.assertEdit(dto.getId());
        return R.ok(pageService.saveSchema(dto.getId(), dto.getSchema()));
    }

    @Operation(summary = "删除页面", description = "逻辑删除页面")
    @RequirePerm("page:delete")
    @PostMapping("/delete")
    public R<Void> delete(@Valid @RequestBody PageActionDTO dto) {
        pageAclService.assertDelete(dto.getId());
        pageService.delete(dto.getId());
        return R.ok();
    }

    @Operation(summary = "发布页面", description = "生成新版本快照并部署到目标环境（env 缺省 prod）")
    @RequirePerm("page:publish")
    @PostMapping("/publish")
    public R<PageMetaVO> publish(@Valid @RequestBody PageActionDTO dto) {
        pageAclService.assertPublish(dto.getId());
        return R.ok(pageService.publish(dto.getId(), dto.getEnv(), dto.getEnvs(),
                dto.getVersion(), dto.getRemark(),
                UserContext.getUserId(), UserContext.getUsername()));
    }

    @Operation(summary = "下线页面", description = "env 为空时下线全部环境；指定 env 时只移除该环境部署指针")
    @RequirePerm("page:publish")
    @PostMapping("/offline")
    public R<PageMetaVO> offline(@Valid @RequestBody PageActionDTO dto) {
        pageAclService.assertPublish(dto.getId());
        return R.ok(pageService.offline(dto.getId(), dto.getEnv()));
    }

    @Operation(summary = "部署版本到环境", description = "把已有版本绑定到 test / pre / prod，不产生新版本")
    @RequirePerm("page:publish")
    @PostMapping("/deploy")
    public R<PageEnvVO> deploy(@Valid @RequestBody PageDeployDTO dto) {
        pageAclService.assertPublish(dto.getId());
        return R.ok(pageService.deploy(dto.getId(), dto.getVersion(), dto.getEnv(),
                UserContext.getUserId(), UserContext.getUsername()));
    }

    @Operation(summary = "恢复页面", description = "恢复已删除的页面")
    @PostMapping("/restore")
    public R<PageMetaVO> restore(@Valid @RequestBody PageActionDTO dto) {
        pageAclService.assertEdit(dto.getId());
        return R.ok(pageService.restore(dto.getId()));
    }

    @Operation(summary = "回滚版本", description = "从指定版本快照恢复 schema 到工作副本")
    @RequirePerm("page:rollback")
    @PostMapping("/rollback")
    public R<Map<String, Object>> rollback(@Valid @RequestBody PageRollbackDTO dto) {
        pageAclService.assertEdit(dto.getId());
        return R.ok(pageService.rollback(dto.getId(), dto.getVersion()));
    }

    @Operation(summary = "复制页面", description = "深拷贝页面及其 schema，生成新页面")
    @RequirePerm("page:create")
    @PostMapping("/copy")
    public R<PageMetaVO> copy(@Valid @RequestBody PageCopyDTO dto) {
        pageAclService.assertView(dto.getId());
        return R.ok(pageService.copy(dto.getId(), dto.getName(),
                UserContext.getUserId(), UserContext.getUsername()));
    }

    @Operation(summary = "存为模板", description = "将页面保存为可复用模板")
    @RequirePerm("page:update")
    @PostMapping("/template")
    public R<Map<String, Object>> saveAsTemplate(@Valid @RequestBody PageTemplateDTO dto) {
        pageAclService.assertEdit(dto.getId());
        return R.ok(pageService.saveAsTemplate(dto.getId(), dto.getName(), dto.getDescription(),
                UserContext.getUserId(), UserContext.getUsername()));
    }

    @Operation(summary = "设置模块", description = "将页面归属到指定模块")
    @RequirePerm("page:update")
    @PostMapping("/module")
    public R<PageMetaVO> setModule(@Valid @RequestBody PageModuleDTO dto) {
        pageAclService.assertEdit(dto.getId());
        return R.ok(pageService.setModule(dto.getId(), dto.getModuleId()));
    }

    @Operation(summary = "版本列表", description = "查询页面的历史版本记录，envs 表示当前指向该版本的环境")
    @PostMapping("/versions")
    public R<List<PageVersionVO>> versions(@Valid @RequestBody PageVersionsDTO dto) {
        pageAclService.assertView(dto.getId());
        return R.ok(pageService.versions(dto.getId()));
    }
}
