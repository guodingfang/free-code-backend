package com.free.knowledge.service;

import com.free.knowledge.model.dto.DocLinkDTO;
import com.free.knowledge.model.dto.LinkListDTO;
import com.free.knowledge.model.dto.MetricBatchLinkDTO;
import com.free.knowledge.model.vo.DocMetricLinkVO;
import com.free.knowledge.model.vo.DocPageLinkVO;
import com.free.knowledge.model.vo.LinkListResultVO;

import java.util.List;

public interface DocLinkService {

    DocPageLinkVO bindPage(DocLinkDTO dto);

    void unbindPage(DocLinkDTO dto);

    /** documentId 与 pageId 至少传一个 */
    List<DocPageLinkVO> listPageLinks(Long documentId, Long pageId);

    List<DocPageLinkVO> listPageLinksByDocument(Long documentId);

    DocMetricLinkVO bindMetric(DocLinkDTO dto);

    /** 确认 / 忽略一条自动发现的指标关联（status = confirmed / rejected） */
    DocMetricLinkVO updateMetricStatus(DocLinkDTO dto, String status);

    /** 批量绑定：一个文档 ↔ 多个指标；逐条校验，单条失败不影响其它 */
    BatchResult batchBindMetric(MetricBatchLinkDTO dto);

    void unbindMetric(DocLinkDTO dto);

    /** documentId 与 metricId 至少传一个 */
    List<DocMetricLinkVO> listMetricLinks(Long documentId, Long metricId);

    List<DocMetricLinkVO> listMetricLinksByDocument(Long documentId);

    /** 统一关联查询：sourceType 决定方向，targetType 可选过滤 */
    LinkListResultVO listLinks(LinkListDTO dto);

    /** 删除任意一种关联记录（页面关联 / 指标关联 / 指标数据源绑定），不存在报 1100 */
    void deleteLink(Long id);

    record BatchResult(java.util.List<DocMetricLinkVO> bound, java.util.List<Failure> failed) {
    }

    record Failure(Long metricId, String message) {
    }
}
