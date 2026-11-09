package com.free.knowledge.model.projection;

import lombok.Data;

import java.util.List;

/**
 * embed 任务的候选切块投影：切块字段 + 检索过滤需要的文档主档字段。
 * <p>
 * 文档字段必须来自 {@code rq_document}（主档），不能取 {@code rq_chunk} 上的导入快照，
 * 否则文档改归属/密级后向量 payload 会永久过期。
 */
@Data
public class EmbedCandidate {

    private Long chunkId;

    private Long documentId;

    private Integer version;

    private Integer chunkNo;

    private String chunkType;

    private String headingPath;

    private String text;

    private List<String> metricCodes;

    private String contentHash;

    /** 文档标题，拼 embedding 输入用 */
    private String documentTitle;

    private Long moduleId;

    private String docType;

    private String sensitivity;

    private String docStatus;

    /** 文档标签；检索过滤以主档为准 */
    private List<String> tags;

    private String embeddingStatus;

    private String embeddingModel;

    private Integer embeddingDim;
}
