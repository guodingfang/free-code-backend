package com.free.knowledge.model.entity;

import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.free.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 知识域任务记录（rq_job）。
 * <p>
 * P0 的导入 / 重建 / 页面索引都是同步执行，但仍落任务行，便于前端排查与 P1 改异步。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("rq_job")
public class RqJob extends BaseEntity {

    /** ingest / reindex / page_index / embed / plan / generate / repair */
    private String jobType;

    private Long bizId;

    /** queued / running / waiting_confirm / succeeded / failed */
    private String status;

    private String stage;

    private Long userId;

    private String username;

    private Long moduleId;

    private Long pageId;

    private String inputRef;

    private String outputRef;

    private String errorCode;

    private String errorMessage;

    private Integer attempts;

    private Integer tokenIn;

    private Integer tokenOut;

    private Long latencyMs;

    private LocalDateTime startedAt;

    private LocalDateTime finishedAt;

    @TableLogic
    private Integer deleted;
}
