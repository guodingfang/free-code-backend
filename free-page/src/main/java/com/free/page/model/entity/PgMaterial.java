package com.free.page.model.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler;
import com.free.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.util.List;

/**
 * 页面物料元数据（MySQL）。二进制正文在 free_page Mongo 的 GridFS bucket
 * {@code page_materials}，由 {@link #gridFsId} 定位。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName(value = "pg_material", autoResultMap = true)
public class PgMaterial extends BaseEntity {

    /** 展示名称 */
    private String name;

    /** 物料类型：image / icon / json / file */
    private String type;

    /** 上传时的原始文件名（已去掉路径与控制字符） */
    private String filename;

    /** 按文件内容识别出的 MIME 类型；通用文件固定 application/octet-stream */
    private String contentType;

    /** 字节数 */
    private Long size;

    /** 位图宽高（仅图片/部分图标有值） */
    private Integer width;
    private Integer height;

    /** 文件内容 SHA-256 */
    private String sha256;

    /** GridFS 文件 id */
    private String gridFsId;

    /** 对外资源 key（不可枚举，URL 为 /api/materials/asset?key=...） */
    private String assetKey;

    /** 上传人（逻辑引用 free_system.sys_user.id） */
    private Long uploaderId;
    private String uploaderName;

    /** 所属空间 ID（pg_material_space.id；历史数据启动时回填为默认空间） */
    private Long spaceId;

    /** 标签数组（JSON 列），最多 10 个 */
    @TableField(typeHandler = JacksonTypeHandler.class)
    private List<String> tags;

    @TableLogic
    private Integer deleted;
}
