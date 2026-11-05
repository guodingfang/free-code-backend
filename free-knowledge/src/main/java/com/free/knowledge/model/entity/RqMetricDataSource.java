package com.free.knowledge.model.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler;
import com.free.common.base.BaseEntity;
import com.free.knowledge.model.dto.FieldMappingDTO;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.util.List;
import java.util.Map;

/**
 * 指标与数据源绑定（rq_metric_datasource）。
 * <p>
 * (metric_id, data_source_id, env) 唯一；field_mapping 描述结果字段到图表 / 指标参数的映射，
 * 形如 {@code {"x":"month","y":"balance"}}。data_source_code 是冗余快照，用于展示与漂移检测。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName(value = "rq_metric_datasource", autoResultMap = true)
public class RqMetricDataSource extends BaseEntity {

    private Long metricId;

    private Long dataSourceId;

    private String dataSourceCode;

    @TableField(typeHandler = JacksonTypeHandler.class)
    private Map<String, Object> fieldMapping;

    /** 新版数组契约：{sourcePath, metricField, transform} */
    @TableField(typeHandler = JacksonTypeHandler.class)
    private List<FieldMappingDTO> fieldMappings;

    /** test / pre / prod */
    private String env;

    private Integer priority;

    /** 1 启用 / 0 停用 */
    private Integer status;

    @TableLogic
    private Integer deleted;
}
