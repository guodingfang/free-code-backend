package com.free.knowledge.controller;

import com.free.common.core.R;
import com.free.knowledge.model.dto.KnowledgeRetrieveDTO;
import com.free.knowledge.model.dto.MetricResolveDTO;
import com.free.knowledge.model.dto.PageIndexRebuildDTO;
import com.free.knowledge.model.dto.PageReferenceQueryDTO;
import com.free.knowledge.service.ComponentCapabilityService;
import com.free.knowledge.service.GenExemplarService;
import com.free.knowledge.service.MetricService;
import com.free.knowledge.service.PageIndexService;
import com.free.knowledge.service.PageReferenceService;
import com.free.knowledge.service.SearchService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 服务间内部接口。网关不路由 /internal/**；调用方必须带 X-Internal-Token。
 * <p>
 * free-page 发布 / 部署后回调这里重建页面索引，失败只告警（fail-open），不影响发布主流程；
 * free-ai 规划 / 生成前调用 retrieve 取知识引用。
 */
@Tag(name = "内部接口", description = "仅供服务间调用，需 X-Internal-Token")
@RestController
@RequestMapping("/internal/knowledge")
@RequiredArgsConstructor
public class InternalKnowledgeController {

    private final PageIndexService pageIndexService;
    private final SearchService searchService;
    private final MetricService metricService;
    private final PageReferenceService pageReferenceService;
    private final GenExemplarService genExemplarService;

    @Operation(summary = "重建页面索引（内部）",
            description = "建议由 free-page 发布回调直接推送 schema；也支持只传 pageId 由本服务回查")
    @PostMapping("/pages/index")
    public R<?> indexPage(@Valid @RequestBody PageIndexRebuildDTO dto) {
        return R.ok(pageIndexService.rebuild(dto, null, null));
    }

    @Operation(summary = "知识检索（内部）",
            description = "供 free-ai 取知识引用：mode=hybrid 优先，向量不可用时自动退回 keyword；"
                    + "只返回 active 文档、默认排除 confidential，正文按 maxCharsPerChunk 截断")
    @PostMapping("/retrieve")
    public R<?> retrieve(@Valid @RequestBody KnowledgeRetrieveDTO dto) {
        return R.ok(searchService.retrieve(dto));
    }

    @Operation(summary = "指标解析（内部）",
            description = "供 free-ai 注入规划 / 生成上下文：按 code 列表或关键词返回 active 指标，"
                    + "只带定义与绑定数据源 code，不带数据源契约")
    @PostMapping("/metrics/resolve")
    public R<?> resolveMetrics(@Valid @RequestBody MetricResolveDTO dto) {
        return R.ok(metricService.resolve(dto));
    }

    @Operation(summary = "参考页面（内部）",
            description = "供 free-ai 参考同模块已发布页面的 API / 字典 / 变量 / 绑定；"
                    + "已脱敏，不返回 headers / interceptors / mockData。"
                    + "已发布页面不足时会用「生成范例池」补齐（key 是需求原文）")
    @PostMapping("/pages/reference")
    public R<?> referencePages(@RequestBody PageReferenceQueryDTO dto) {
        return R.ok(pageReferenceService.reference(dto));
    }

    @Operation(summary = "范例入库（内部）",
            description = "由挖掘脚本从「校验零错误」的历史生成结果里批量上报；"
                    + "按 schemaHash 幂等，重复上报不会让池子虚增。"
                    + "只收零错误产物 —— 有 error 的结果不可信，当范例会教坏模型")
    @PostMapping("/exemplars/ingest")
    public R<?> ingestExemplars(@RequestBody Map<String, Object> body) {
        Object items = body == null ? null : body.get("items");
        if (!(items instanceof List<?> list)) {
            return R.ok(genExemplarService.ingest(List.of()));
        }
        List<Map<String, Object>> normalized = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> raw) {
                Map<String, Object> row = new LinkedHashMap<>();
                raw.forEach((key, value) -> row.put(String.valueOf(key), value));
                normalized.add(row);
            }
        }
        return R.ok(genExemplarService.ingest(normalized));
    }
}
