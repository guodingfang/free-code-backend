package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

@Data
@Schema(description = "语雀子树同步结果")
public class YuqueSyncResultVO {

    @Schema(description = "知识库命名空间，同时作为 sourceSpace")
    private String namespace;

    @Schema(description = "本次解析到的 bookId")
    private Long bookId;

    @Schema(description = "限定同步的目录节点 uuid；null 表示整库")
    private String tocRootUuid;

    /** 本次实际处理的文档数（受 limit 约束），与 Confluence 的 scanned 语义一致 */
    private Integer scanned;

    /** 同步范围内（子树内）的文档总数；用于展示进度「已处理 N / 共 M」 */
    private Integer total;

    private Integer created;

    private Integer updated;

    /** 内容未变，或语雀 content_updated_at 未变 */
    private Integer unchanged;

    /** 格式不支持 Markdown（数据表 / 电子表格 / 白板）而跳过的文档数 */
    private Integer skipped;

    private Integer failed;

    /** 本次未出现而被置为 archived 的文档数 */
    private Integer archived;

    /** 列表还有下一页（limit 截断） */
    private Boolean truncated;

    /** 续扫游标：truncated=true 时下一次请求传为 start；否则为 null */
    private Integer nextStart;

    /** 跳过明细，最多 50 条；含 slug 与原因 */
    private List<String> skips = new ArrayList<>();

    /** 失败明细，最多 50 条 */
    private List<String> errors = new ArrayList<>();

    /** skips / errors 是否被截断 */
    private Boolean detailsTruncated;

    private Long jobId;

    private Long costMs;
}
