package com.free.knowledge.model.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler;
import com.free.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.util.List;

/**
 * 指标定义（rq_metric）。
 * <p>
 * code 是跨文档引用的稳定标识，创建后不可修改；计算方式默认 remote（三方接口），
 * local / metric_service 仅预留，平台 P0 不执行公式。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName(value = "rq_metric", autoResultMap = true)
public class RqMetric extends BaseEntity {

    /** 指标编码，统一大写存储 */
    private String code;

    private String name;

    private String definition;

    private String unit;

    /** remote / local / metric_service */
    private String calcMode;

    private String formulaRef;

    /** day / month / year */
    private String granularity;

    @TableField(typeHandler = JacksonTypeHandler.class)
    private List<String> dimensions;

    private Long moduleId;

    private Long ownerId;

    private String ownerName;

    /** active / archived */
    private String status;

    @TableLogic
    private Integer deleted;
}
