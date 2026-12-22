package com.free.knowledge.model.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler;
import com.free.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 页面逻辑摘要索引（rq_page_index），从 PageSchema 派生，可随时重建。
 * <p>
 * 页面本身仍是 free-page 的事实源；本表只服务于知识检索与 AI 规划。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName(value = "rq_page_index", autoResultMap = true)
public class RqPageIndex extends BaseEntity {

    private Long pageId;

    private String pageName;

    private Long moduleId;

    /** 索引时页面的语义化版本号（1.0.x） */
    private String publishedVersion;

    /** Mongo rq_page_logic._id */
    private String schemaRef;

    private String schemaHash;

    /** 可检索摘要 */
    private String summary;

    @TableField(typeHandler = JacksonTypeHandler.class)
    private List<String> elementTypes;

    @TableField(typeHandler = JacksonTypeHandler.class)
    private List<String> apiCodes;

    @TableField(typeHandler = JacksonTypeHandler.class)
    private List<String> dictTypes;

    @TableField(typeHandler = JacksonTypeHandler.class)
    private List<String> variableCodes;

    @TableField(typeHandler = JacksonTypeHandler.class)
    private List<String> dataSourceCodes;

    private Integer componentCount;

    private LocalDateTime lastIndexedAt;

    @TableLogic
    private Integer deleted;
}
