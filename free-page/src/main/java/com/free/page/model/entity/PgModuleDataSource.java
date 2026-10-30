package com.free.page.model.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;

/**
 * 模块-数据源关联实体
 */
@Data
@TableName("pg_module_data_source")
public class PgModuleDataSource implements Serializable {

    private static final long serialVersionUID = 1L;

    private Long moduleId;
    private Long dataSourceId;
}
