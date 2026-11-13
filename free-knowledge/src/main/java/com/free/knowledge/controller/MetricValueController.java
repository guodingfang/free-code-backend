package com.free.knowledge.controller;

import com.free.common.core.R;
import com.free.knowledge.model.dto.MetricValuesDTO;
import com.free.knowledge.model.vo.MetricValueVO;
import com.free.knowledge.service.MetricValueService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "指标值", description = "P2-5 指标真实取数")
@RestController
@RequestMapping("/api/knowledge/metrics")
@RequiredArgsConstructor
public class MetricValueController {

    private final MetricValueService metricValueService;

    @Operation(summary = "查询指标值",
            description = "当前接入陕西新能源首页：年度收益 / 本月收益 / 本月发电量 / 本月均价")
    @PostMapping("/values")
    public R<List<MetricValueVO>> values(@RequestBody MetricValuesDTO dto) {
        return R.ok(metricValueService.values(dto));
    }
}
