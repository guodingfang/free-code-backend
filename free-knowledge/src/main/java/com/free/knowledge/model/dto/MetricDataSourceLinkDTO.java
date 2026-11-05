package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * 指标 ↔ 数据源关联操作。
 * <p>
 * 与 §3.5 契约一致，统一走 {@code POST /api/knowledge/links/data-source}，
 * 用 action 区分 bind / unbind / list：
 * <ul>
 *   <li>bind：metricId + dataSourceId 必填，按 (metricId, dataSourceId, env) upsert</li>
 *   <li>unbind：优先按 id；否则按 metricId + dataSourceId + env，幂等</li>
 *   <li>list：metricId 必填</li>
 * </ul>
 */
@Data
@Schema(description = "指标与数据源关联操作")
public class MetricDataSourceLinkDTO {

    @Schema(description = "bind / unbind / list；缺省 bind", requiredMode = Schema.RequiredMode.REQUIRED)
    private String action;

    @Schema(description = "绑定记录 ID，unbind 时可用")
    private Long id;

    @Schema(description = "指标 ID")
    private Long metricId;

    @Schema(description = "数据源 ID（free-page pg_data_source.id）")
    private Long dataSourceId;

    @Schema(description = "数据源编码快照")
    private String dataSourceCode;

    @Schema(description = "字段映射（旧版 Map 兼容），如 {\"x\":\"month\",\"y\":\"balance\"}")
    private Map<String, Object> fieldMapping;

    @Schema(description = "字段映射（新版数组契约，优先于 fieldMapping）")
    private List<FieldMappingDTO> fieldMappings;

    @Schema(description = "环境：test / pre / prod，缺省 prod")
    private String env;

    @Schema(description = "优先级，越小越优先，缺省 0")
    private Integer priority;

    @Schema(description = "1 启用 / 0 停用，缺省 1")
    private Integer status;
}
