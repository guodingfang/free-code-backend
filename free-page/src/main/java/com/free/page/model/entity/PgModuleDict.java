package com.free.page.model.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;

/**
 * 模块-字典关联实体
 */
@Data
@TableName("pg_module_dict")
public class PgModuleDict implements Serializable {

    private static final long serialVersionUID = 1L;

    private Long moduleId;
    private Long dictId;
}
