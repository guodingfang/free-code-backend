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
 * 知识文档主档（rq_document）。
 * <p>
 * 内容本体不在 MySQL：每个版本的原始 Markdown 存 Mongo {@code rq_doc_contents}，
 * 切块存 {@code rq_chunk}，本表只保留身份、归属、密级与当前版本指针。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName(value = "rq_document", autoResultMap = true)
public class RqDocument extends BaseEntity {

    /** 文档编码，导入时生成（DOC-{id}），创建后不可改 */
    private String code;

    private String title;

    /** requirement / design / metric / other */
    private String docType;

    /** manual / api / upload / confluence */
    private String sourceType;

    /** 来源定位：upload=原始文件名 / confluence=pageId */
    private String sourceRef;

    /** Confluence spaceKey */
    private String sourceSpace;

    /** 来源版本：confluence=页面版本号 / upload=文件 sha256 前 16 位 */
    private String sourceVersion;

    /** 归属模块，NULL 表示全局 */
    private Long moduleId;

    /** draft / active / archived */
    private String status;

    /** public / internal / confidential */
    private String sensitivity;

    private Long ownerId;

    /** 操作者用户名快照 */
    private String ownerName;

    @TableField(typeHandler = JacksonTypeHandler.class)
    private List<String> tags;

    /** 当前版本号；0 表示尚未成功入库 */
    private Integer currentVersion;

    @TableLogic
    private Integer deleted;
}
