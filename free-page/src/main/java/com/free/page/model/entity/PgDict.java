package com.free.page.model.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler;
import com.free.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.util.List;
import java.util.Map;

@Data
@EqualsAndHashCode(callSuper = true)
@TableName(value = "pg_dict", autoResultMap = true)
public class PgDict extends BaseEntity {

    private String dictType;
    private String dictTypeName;
    private Long moduleId;

    @TableField(typeHandler = JacksonTypeHandler.class)
    private List<Map<String, String>> items;

    private String remark;

    @TableLogic
    private Integer deleted;
}
