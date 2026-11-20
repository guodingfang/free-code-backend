package com.free.knowledge.controller;

import com.free.common.core.R;
import com.free.common.security.RequirePerm;
import com.free.knowledge.model.dto.ComponentCapabilityListDTO;
import com.free.knowledge.service.ComponentCapabilityService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "组件能力", description = "从 free-page 组件注册表同步的机器可读目录，供 AI 规划 / 生成使用")
@RestController
@RequestMapping("/api/knowledge/components")
@RequiredArgsConstructor
public class ComponentCapabilityController {

    private final ComponentCapabilityService componentCapabilityService;

    @Operation(summary = "组件能力列表", description = "按 code / 名称 / 描述关键词、分组、类别过滤；"
            + "列表不返回契约明细，需要完整契约请调 detail")
    @PostMapping("/list")
    public R<?> list(@RequestBody ComponentCapabilityListDTO dto) {
        return R.ok(componentCapabilityService.list(dto));
    }

    @Operation(summary = "组件能力详情", description = "按组件 code（即 PageSchema element.type）查询，"
            + "返回派生契约：propsSchema / eventsSchema / slotsSchema / bindingSchema / styleDefaults")
    @GetMapping("/detail")
    public R<?> detail(@RequestParam String type) {
        return R.ok(componentCapabilityService.detail(type));
    }

    @Operation(summary = "组件知识统计",
            description = "组件总数、平均置信度、useWhen / semanticDesc 覆盖率；"
                    + "用于 AI 自成长看板判断「组件知识是否在积累」。"
                    + "avgConfidence 长期停在 0.3 说明知识自生长没有生效")
    @GetMapping("/knowledge/stats")
    public R<?> knowledgeStats() {
        return R.ok(componentCapabilityService.stats());
    }

    @Operation(summary = "同步组件能力",
            description = "从 free-page POST /api/components/list（includeSchema=1）拉取已发布组件并 upsert；"
                    + "用组件描述符派生契约。schemaSource 为 registry / manual 的契约不会被覆盖")
    @RequirePerm("knowledge:ops:manage")
    @PostMapping("/sync")
    public R<?> sync() {
        return R.ok(componentCapabilityService.sync());
    }
}
