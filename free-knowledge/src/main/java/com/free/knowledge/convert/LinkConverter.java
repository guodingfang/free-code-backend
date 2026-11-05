package com.free.knowledge.convert;

import com.free.knowledge.model.entity.RqDocMetricLink;
import com.free.knowledge.model.entity.RqDocPageLink;
import com.free.knowledge.model.vo.DocMetricLinkVO;
import com.free.knowledge.model.vo.DocPageLinkVO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.ReportingPolicy;

/**
 * 文档关联实体到 VO 的投影。
 * <p>
 * 目标名称 / 失效标记由 service 实时解析后回填。
 */
@Mapper(componentModel = "spring",
        unmappedTargetPolicy = ReportingPolicy.ERROR,
        unmappedSourcePolicy = ReportingPolicy.IGNORE)
public interface LinkConverter {

    @Mapping(target = "pageName", ignore = true)
    @Mapping(target = "stale", ignore = true)
    @Mapping(target = "staleReason", ignore = true)
    DocPageLinkVO toPageLinkVO(RqDocPageLink link);

    @Mapping(target = "metricCode", ignore = true)
    @Mapping(target = "metricName", ignore = true)
    DocMetricLinkVO toMetricLinkVO(RqDocMetricLink link);
}
