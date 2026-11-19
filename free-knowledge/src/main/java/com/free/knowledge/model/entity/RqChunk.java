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
 * 文档切块（rq_chunk），P0 的关键词检索单元。
 * <p>
 * {@code heading_path + text} 上有 ngram FULLTEXT 索引；重建索引时按
 * (document_id, version) 物理删除旧行，不保留派生数据历史。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName(value = "rq_chunk", autoResultMap = true)
public class RqChunk extends BaseEntity {

    private Long documentId;

    private Integer version;

    /** 同一文档版本内从 1 开始 */
    private Integer chunkNo;

    /** requirement / metric_def / acceptance / table / narrative */
    private String chunkType;

    private String headingPath;

    /** 起始页（1 起）；非 OCR 文档为 null */
    private Integer pageStart;

    /** 结束页（1 起）；跨页块取最大值 */
    private Integer pageEnd;

    private String text;

    private Integer textLen;

    private Long moduleId;

    @TableField(typeHandler = JacksonTypeHandler.class)
    private List<Long> pageIds;

    @TableField(typeHandler = JacksonTypeHandler.class)
    private List<String> metricCodes;

    @TableField(typeHandler = JacksonTypeHandler.class)
    private List<String> tags;

    private String sensitivity;

    private String contentHash;

    /** none / pending / embedded / failed（P0 恒为 none） */
    private String embeddingStatus;

    private String embeddingModel;

    private Integer embeddingDim;

    /** Qdrant point id（P1） */
    private String vectorId;

    @TableLogic
    private Integer deleted;
}
