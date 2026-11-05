package com.free.knowledge.model.vo;

import com.free.knowledge.model.dto.FieldMappingDTO;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Data
@Schema(description = "指标与数据源绑定")
public class MetricDataSourceVO {

    private Long id;

    private Long metricId;

    private Long dataSourceId;

    private String dataSourceCode;

    @Schema(description = "数据源名称，从 free-page 实时回填；不可达时为 null")
    private String dataSourceName;

    @Schema(description = "绑定的数据源是否已失效（不存在或暂时不可达）")
    private Boolean stale;

    @Schema(description = "missing=确认不存在；unreachable=free-page 暂时不可达")
    private String staleReason;

    @Schema(description = "旧版 Map 字段映射")
    private Map<String, Object> fieldMapping;

    @Schema(description = "新版数组字段映射")
    private List<FieldMappingDTO> fieldMappings;

    private String env;

    private Integer priority;

    private Integer status;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
