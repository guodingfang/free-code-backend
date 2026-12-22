package com.free.page.model.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.free.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 页面环境部署指针：某个页面在某个环境当前指向的发布版本。
 * <p>
 * 版本快照（{@link PgPageVersion}）是环境无关的，部署指针只做引用切换，
 * 因此同一份快照可以同时被 test / pre / prod 指向。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("pg_page_env")
public class PgPageEnv extends BaseEntity {

    private Long pageId;

    /** test / pre / prod */
    private String env;

    /** 语义化版本号（1.0.x）；历史整数迁移为 1.0.N */
    private String version;

    /** MongoDB page_schema_versions._id，冗余自 pg_page_version 便于直接定位快照 */
    private String schemaRef;

    private String operator;

    /** 部署人用户 ID（逻辑引用 free_system.sys_user.id） */
    private Long operatorId;

    private LocalDateTime deployedAt;
}
