package com.free.knowledge.convert;

import com.free.knowledge.model.entity.RqMetric;
import com.free.knowledge.model.entity.RqMetricDataSource;
import com.free.knowledge.model.vo.MetricDataSourceVO;
import com.free.knowledge.model.vo.MetricDetailVO;
import com.free.knowledge.model.vo.MetricVO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.Mappings;
import org.mapstruct.ReportingPolicy;

/**
 * 指标相关实体到 VO 的投影。
 * <p>
 * 数据源名称与失效标记由 service 实时查询后回填，Converter 不参与。
 */
@Mapper(componentModel = "spring",
        unmappedTargetPolicy = ReportingPolicy.ERROR,
        unmappedSourcePolicy = ReportingPolicy.IGNORE)
public interface MetricConverter {

    @Mapping(target = "dimensions",
            expression = "java(metric.getDimensions() == null ? java.util.List.of() : metric.getDimensions())")
    MetricVO toVO(RqMetric metric);

    @Mappings({
            @Mapping(target = "dimensions",
                    expression = "java(metric.getDimensions() == null ? java.util.List.of() : metric.getDimensions())"),
            @Mapping(target = "dataSources", ignore = true)
    })
    MetricDetailVO toDetailVO(RqMetric metric);

    @Mappings({
            @Mapping(target = "fieldMapping",
                    expression = "java(link.getFieldMapping() == null ? java.util.Map.of() : link.getFieldMapping())"),
            @Mapping(target = "fieldMappings",
                    expression = "java(link.getFieldMappings() == null ? java.util.List.of() : link.getFieldMappings())"),
            @Mapping(target = "dataSourceName", ignore = true),
            @Mapping(target = "stale", ignore = true),
            @Mapping(target = "staleReason", ignore = true)
    })
    MetricDataSourceVO toVO(RqMetricDataSource link);
}
