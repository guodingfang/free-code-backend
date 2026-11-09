package com.free.knowledge.controller;

import com.free.common.core.R;
import com.free.common.exception.BusinessException;
import com.free.common.constant.ResultCode;
import com.free.knowledge.model.dto.DocLinkDTO;
import com.free.knowledge.model.dto.LinkDeleteDTO;
import com.free.knowledge.model.dto.LinkListDTO;
import com.free.knowledge.model.dto.MetricBatchLinkDTO;
import com.free.knowledge.model.dto.MetricDataSourceLinkDTO;
import com.free.knowledge.model.vo.LinkListResultVO;
import com.free.knowledge.service.DocLinkService;
import com.free.knowledge.service.MetricService;
import com.free.knowledge.service.support.KnowledgeConstants;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Locale;

@Tag(name = "知识关联", description = "文档 ↔ 页面 / 文档 ↔ 指标 / 指标 ↔ 数据源")
@RestController
@RequestMapping("/api/knowledge/links")
@RequiredArgsConstructor
public class LinkController {

    private final MetricService metricService;
    private final DocLinkService docLinkService;

    @Operation(summary = "指标 ↔ 数据源",
            description = "body.action：bind 绑定（按 metricId + dataSourceId + env upsert，含 fieldMapping）、"
                    + "unbind 解绑（优先 id，否则 metricId + dataSourceId + env，幂等）、list 查询绑定列表")
    @PostMapping("/data-source")
    public R<?> dataSource(@Valid @RequestBody MetricDataSourceLinkDTO dto) {
        String action = resolveAction(dto.getAction());
        return switch (action) {
            case KnowledgeConstants.LINK_ACTION_BIND -> R.ok(metricService.bindDataSource(dto));
            case KnowledgeConstants.LINK_ACTION_UNBIND -> {
                metricService.unbindDataSource(dto);
                yield R.ok(null);
            }
            case KnowledgeConstants.LINK_ACTION_LIST -> {
                if (dto.getMetricId() == null) {
                    throw new BusinessException(ResultCode.PARAM_ERROR, "metricId 不能为空");
                }
                yield R.ok(metricService.listDataSources(dto.getMetricId()));
            }
            default -> throw unsupportedAction(dto.getAction());
        };
    }

    @Operation(summary = "文档 ↔ 页面",
            description = "body.action：bind 绑定（按 documentId + pageId + relationType upsert，缺省 relationType=implements）、"
                    + "unbind 解绑（优先 id，否则 documentId + pageId（+ relationType，缺省删全部），幂等）、"
                    + "list 查询（documentId 与 pageId 至少一个）")
    @PostMapping("/page")
    public R<?> page(@Valid @RequestBody DocLinkDTO dto) {
        String action = resolveAction(dto.getAction());
        return switch (action) {
            case KnowledgeConstants.LINK_ACTION_BIND -> R.ok(docLinkService.bindPage(dto));
            case KnowledgeConstants.LINK_ACTION_UNBIND -> {
                docLinkService.unbindPage(dto);
                yield R.ok(null);
            }
            case KnowledgeConstants.LINK_ACTION_LIST ->
                    R.ok(docLinkService.listPageLinks(dto.getDocumentId(), dto.getPageId()));
            default -> throw unsupportedAction(dto.getAction());
        };
    }

    @Operation(summary = "文档 ↔ 指标",
            description = "body.action：bind 绑定（按 documentId + metricId + relationType upsert，缺省 relationType=defines；"
                    + "evidenceChunkId 必须属于该文档）、unbind 解绑（优先 id，否则 documentId + metricId（+ relationType），幂等）、"
                    + "list 查询（documentId 与 metricId 至少一个）、"
                    + "confirm / reject 确认或忽略自动发现的关联（优先 id，否则 documentId + metricId）")
    @PostMapping("/metric")
    public R<?> metric(@Valid @RequestBody DocLinkDTO dto) {
        String action = resolveAction(dto.getAction());
        return switch (action) {
            case KnowledgeConstants.LINK_ACTION_BIND -> R.ok(docLinkService.bindMetric(dto));
            case KnowledgeConstants.LINK_ACTION_UNBIND -> {
                docLinkService.unbindMetric(dto);
                yield R.ok(null);
            }
            case KnowledgeConstants.LINK_ACTION_LIST ->
                    R.ok(docLinkService.listMetricLinks(dto.getDocumentId(), dto.getMetricId()));
            case KnowledgeConstants.LINK_ACTION_CONFIRM ->
                    R.ok(docLinkService.updateMetricStatus(dto, KnowledgeConstants.LINK_STATUS_CONFIRMED));
            case KnowledgeConstants.LINK_ACTION_REJECT ->
                    R.ok(docLinkService.updateMetricStatus(dto, KnowledgeConstants.LINK_STATUS_REJECTED));
            default -> throw unsupportedAction(dto.getAction());
        };
    }

    @Operation(summary = "批量绑定文档与指标",
            description = "一个文档绑定多个指标；逐条校验，单条失败不影响其它。"
                    + "已存在的关联会更新为 confirmed，返回 bound / failed 两部分")
    @PostMapping("/metric/batch")
    public R<DocLinkService.BatchResult> batchMetric(
            @Valid @RequestBody MetricBatchLinkDTO dto) {
        return R.ok(docLinkService.batchBindMetric(dto));
    }

    @Operation(summary = "统一查询关联",
            description = "sourceType=document / page / metric / dataSource，sourceId 必填；"
                    + "targetType 可选用于过滤方向。返回列表项含 sourceName / targetName / stale"
                    + "（目标已删除或 free-page 无法解析时为 true）。按 createdAt 倒序。")
    @PostMapping("/list")
    public R<LinkListResultVO> list(@Valid @RequestBody LinkListDTO dto) {
        return R.ok(docLinkService.listLinks(dto));
    }

    @Operation(summary = "删除关联", description = "按关联记录 id 删除页面关联 / 指标关联 / 指标数据源绑定之一")
    @PostMapping("/delete")
    public R<Void> delete(@Valid @RequestBody LinkDeleteDTO dto) {
        docLinkService.deleteLink(dto.getId());
        return R.ok();
    }

    private String resolveAction(String action) {
        return action == null || action.isBlank()
                ? KnowledgeConstants.LINK_ACTION_BIND
                : action.trim().toLowerCase(Locale.ROOT);
    }

    private BusinessException unsupportedAction(String action) {
        return new BusinessException(ResultCode.PARAM_ERROR,
                "action 不支持: " + action + "，可选值 " + KnowledgeConstants.LINK_ACTIONS);
    }
}
