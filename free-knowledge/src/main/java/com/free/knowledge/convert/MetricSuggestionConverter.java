package com.free.knowledge.convert;

import com.free.knowledge.model.entity.RqMetricSuggestion;
import com.free.knowledge.model.vo.MetricSuggestionVO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.ReportingPolicy;

/**
 * 待建指标候选实体到 VO 的投影；documentTitle 由 service 回填。
 */
@Mapper(componentModel = "spring",
        unmappedTargetPolicy = ReportingPolicy.ERROR,
        unmappedSourcePolicy = ReportingPolicy.IGNORE)
public interface MetricSuggestionConverter {

    @Mapping(target = "documentTitle", ignore = true)
    MetricSuggestionVO toVO(RqMetricSuggestion entity);
}
