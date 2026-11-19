package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

@Data
@Schema(description = "文档切块预览")
public class ChunkVO {

    private Long id;

    private Integer chunkNo;

    private String chunkType;

    private String headingPath;

    /** 起始页（1 起）；非 OCR 文档为 null */
    private Integer pageStart;

    /** 结束页（1 起）；跨页块取最大值 */
    private Integer pageEnd;

    /** 预览文本，超长时截断；完整长度见 textLen */
    private String text;

    private Integer textLen;

    /** text 是否因预览被截断；完整切块接口为 false */
    private Boolean truncated;

    private List<String> metricCodes;

    private String embeddingStatus;
}
