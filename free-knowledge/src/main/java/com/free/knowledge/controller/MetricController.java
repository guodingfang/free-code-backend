package com.free.knowledge.controller;

import com.free.common.core.PageResult;
import com.free.common.core.R;
import com.free.common.dto.IdDTO;
import com.free.common.security.UserContext;
import com.free.knowledge.model.dto.MetricCreateDTO;
import com.free.knowledge.model.dto.MetricListDTO;
import com.free.knowledge.model.dto.MetricUpdateDTO;
import com.free.knowledge.model.vo.MetricDetailVO;
import com.free.knowledge.model.vo.MetricVO;
import com.free.knowledge.service.MetricService;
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
}
