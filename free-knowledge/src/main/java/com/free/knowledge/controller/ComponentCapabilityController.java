package com.free.knowledge.controller;

import com.free.common.core.R;
import com.free.common.security.RequirePerm;
import com.free.knowledge.model.dto.ComponentCapabilityListDTO;
import com.free.knowledge.model.dto.ComponentObservationIngestDTO;
import com.free.knowledge.service.ComponentCapabilityService;
import com.free.knowledge.service.ComponentObservationService;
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

@Tag(name = "组件能力", description = "从 free-page 组件注册表同步的机器可读目录，供 AI 规划 / 生成使用")
@RestController
@RequestMapping("/api/knowledge/components")
@RequiredArgsConstructor
public class ComponentCapabilityController {

    private final ComponentCapabilityService componentCapabilityService;
    private final ComponentObservationService componentObservationService;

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

    @Operation(summary = "上报组件属性观测",
            description = "由挖掘脚本从存量「校验零错误」的 PageSchema 聚合后提交；"
                    + "按 (componentType, propPath) 覆盖写入，重复上报不会让样本数虚增。"
                    + "这是自成长的证据层：契约是声明的，观测是模型实际写出来的")
    @RequirePerm("knowledge:ops:manage")
    @PostMapping("/observations/ingest")
    public R<?> ingestObservations(@Valid @RequestBody ComponentObservationIngestDTO dto) {
        return R.ok(componentObservationService.ingest(dto));
    }

    @Operation(summary = "契约与观测的偏差",
            description = "只返回「主类型与契约声明不一致且样本数达标」的属性。"
                    + "命中说明多半是契约派生错了（控件推断与实际取值不符），应改契约")
    @GetMapping("/knowledge/conflicts")
    public R<?> knowledgeConflicts(@RequestParam(defaultValue = "3") int minSamples,
                                   @RequestParam(defaultValue = "50") int limit) {        return R.ok(componentObservationService.conflicts(minSamples, limit));
    }

    @Operation(summary = "观测总览", description = "观测条数 / 覆盖组件数 / 样本总数 / 偏差数")
    @GetMapping("/observations/stats")
    public R<?> observationStats() {
        return R.ok(componentObservationService.stats());
    }

    @Operation(summary = "用观测修正派生契约",
            description = "把「无 enum 且声明为 string、但模型实际总写数字/布尔」的属性类型改正。"
                    + "这类类型是控件推断猜出来的，没有权威依据；"
                    + "带 enum 的属性类型可信，模型写错要靠提示词纠正，不在本次修正范围。"
                    + "schemaSource=registry/manual 的契约一律不动")
    @RequirePerm("knowledge:ops:manage")
    @PostMapping("/knowledge/reconcile")
    public R<?> reconcileKnowledge(@RequestParam(defaultValue = "10") int minSamples) {
        return R.ok(componentObservationService.reconcile(minSamples));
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
