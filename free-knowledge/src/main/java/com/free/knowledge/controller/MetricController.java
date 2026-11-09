package com.free.knowledge.controller;

import com.free.common.core.PageResult;
import com.free.common.core.R;
import com.free.common.dto.IdDTO;
import com.free.common.security.UserContext;
import com.free.knowledge.model.dto.MetricCreateDTO;
import com.free.knowledge.model.dto.MetricListDTO;
import com.free.knowledge.model.dto.MetricSuggestionActionDTO;
import com.free.knowledge.model.dto.MetricSuggestionBatchCreateDTO;
import com.free.knowledge.model.dto.MetricSuggestionBatchDeleteDTO;
import com.free.knowledge.model.dto.MetricSuggestionCreateDTO;
import com.free.knowledge.model.dto.MetricSuggestionListDTO;
import com.free.knowledge.model.dto.MetricSuggestionRebuildDTO;
import com.free.knowledge.model.dto.MetricUpdateDTO;
import com.free.knowledge.model.vo.MetricDetailVO;
import com.free.knowledge.model.vo.MetricSuggestionVO;
import com.free.knowledge.model.vo.MetricVO;
import com.free.knowledge.service.MetricService;
import com.free.knowledge.service.MetricSuggestionService;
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

@Tag(name = "知识指标", description = "指标定义 CRUD；与数据源的绑定走 /api/knowledge/links/data-source")
@RestController
@RequestMapping("/api/knowledge/metrics")
@RequiredArgsConstructor
public class MetricController {

    private final MetricService metricService;
    private final MetricSuggestionService metricSuggestionService;

    @Operation(summary = "指标列表",
            description = "分页查询指标。keyword 匹配编码或名称；status / calcMode / moduleId 精确筛选")
    @PostMapping("/list")
    public R<PageResult<MetricVO>> list(@RequestBody MetricListDTO dto) {
        return R.ok(metricService.list(dto));
    }

    @Operation(summary = "新建指标", description = "code 统一转大写且创建后不可修改")
    @PostMapping("/create")
    public R<MetricVO> create(@Valid @RequestBody MetricCreateDTO dto) {
        return R.ok(metricService.create(dto, UserContext.getUserId(),
                UserContext.getUsername()));
    }

    @Operation(summary = "更新指标", description = "整体更新，code 必须与原值一致")
    @PostMapping("/update")
    public R<MetricVO> update(@Valid @RequestBody MetricUpdateDTO dto) {
        return R.ok(metricService.update(dto));
    }

    @Operation(summary = "指标详情", description = "含数据源绑定列表；id 走 query")
    @GetMapping("/detail")
    public R<MetricDetailVO> detail(@RequestParam Long id) {
        return R.ok(metricService.detail(id));
    }

    @Operation(summary = "删除指标", description = "软删除指标并级联软删其数据源绑定")
    @PostMapping("/delete")
    public R<Void> delete(@Valid @RequestBody IdDTO dto) {
        metricService.delete(dto.getId());
        return R.ok(null);
    }

    // ---------------------------------------------------------------- 待建指标候选

    @Operation(summary = "待建指标候选列表",
            description = "文档导入时自动抽取的候选；status 缺省 pending，可按 documentId / keyword 过滤")
    @PostMapping("/suggestions/list")
    public R<PageResult<MetricSuggestionVO>> listSuggestions(
            @RequestBody MetricSuggestionListDTO dto) {
        return R.ok(metricSuggestionService.list(dto));
    }

    @Operation(summary = "由候选创建指标",
            description = "默认使用候选名 / 单位 / 证据片段，创建为 draft；可覆盖 code 等字段")
    @PostMapping("/suggestions/create")
    public R<MetricSuggestionVO> createFromSuggestion(
            @Valid @RequestBody MetricSuggestionCreateDTO dto) {
        return R.ok(metricSuggestionService.create(dto, UserContext.getUserId(),
                UserContext.getUsername()));
    }

    @Operation(summary = "批量创建待建指标",
            description = "最多 50 个；逐条创建为 draft 并自动关联来源文档，单条失败不影响其它")
    @PostMapping("/suggestions/batch-create")
    public R<MetricSuggestionService.BatchCreateResult> batchCreateFromSuggestions(
            @Valid @RequestBody MetricSuggestionBatchCreateDTO dto) {
        return R.ok(metricSuggestionService.batchCreate(dto, UserContext.getUserId(),
                UserContext.getUsername()));
    }

    @Operation(summary = "忽略待建候选", description = "后续导入不再提示该候选")
    @PostMapping("/suggestions/ignore")
    public R<MetricSuggestionVO> ignoreSuggestion(
            @Valid @RequestBody MetricSuggestionActionDTO dto) {
        return R.ok(metricSuggestionService.ignore(dto.getId()));
    }

    @Operation(summary = "移除待建候选",
            description = "逻辑删除，从列表消失；同一文档重新抽取不会再生成该候选。已创建指标的候选不能移除")
    @PostMapping("/suggestions/delete")
    public R<Void> deleteSuggestion(@Valid @RequestBody MetricSuggestionActionDTO dto) {
        metricSuggestionService.delete(dto.getId());
        return R.ok(null);
    }

    @Operation(summary = "批量移除待建候选",
            description = "最多 100 个；已创建指标的候选会进入 skipped，单条失败不影响其它")
    @PostMapping("/suggestions/batch-delete")
    public R<MetricSuggestionService.BatchDeleteResult> batchDeleteSuggestions(
            @Valid @RequestBody MetricSuggestionBatchDeleteDTO dto) {
        return R.ok(metricSuggestionService.batchDelete(dto));
    }

    @Operation(summary = "重新抽取待建候选",
            description = "按文档当前版本重新抽取；已有 created / ignored 的候选不会被覆盖")
    @PostMapping("/suggestions/rebuild")
    public R<MetricSuggestionService.SuggestionResult> rebuildSuggestions(
            @Valid @RequestBody MetricSuggestionRebuildDTO dto) {
        return R.ok(metricSuggestionService.rebuild(dto, UserContext.getUserId(),
                UserContext.getUsername()));
    }
}
