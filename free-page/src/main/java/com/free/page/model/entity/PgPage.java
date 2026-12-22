package com.free.page.model.entity;

import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.free.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

@Data
@EqualsAndHashCode(callSuper = true)
@TableName("pg_page")
public class PgPage extends BaseEntity {

    private String name;
    private String description;
    private String status;
    /** 语义化版本号（1.0.x）；历史整数迁移为 1.0.N */
    private String version;
    private String author;
    /** 创建者用户 ID（逻辑引用 free_system.sys_user.id） */
    private Long authorId;
    private String previewImg;
    private Long moduleId;
    /**
     * 访问路径原文（保留大小写，仅用于展示 / 生成链接）。
     * <p>
     * 为空表示该页面只能用 {@code /<pageId>} 访问。
     */
    private String path;
    /**
     * 规范化路径：小写、合并连续斜杠、去首尾斜杠。
     * <p>
     * 唯一索引与按路径查询都走这一列；由 {@code PagePathSupport} 生成，不要手写。
     */
    private String pathNorm;
    @TableLogic
    private Integer deleted;
}
