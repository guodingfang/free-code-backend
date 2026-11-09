package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

@Data
@Schema(description = "Confluence 空间同步结果")
public class ConfluenceSyncResultVO {

    private String spaceKey;

    /** 本次扫描的页面数 */
    private Integer scanned;

    private Integer created;

    private Integer updated;

    /** 页面版本未变，或正文 hash 未变 */
    private Integer unchanged;

    private Integer failed;

    /** 本次未出现而被置为 archived 的文档数 */
    private Integer archived;

    /** 列表还有下一页（limit 截断） */
    private Boolean truncated;

    /** 续扫游标：truncated=true 时下一次请求传为 start；否则为 null */
    private Integer nextStart;

    /** 失败明细，最多 50 条 */
    private List<String> errors = new ArrayList<>();

    /** errors 是否被截断 */
    private Boolean errorsTruncated;

    private Long jobId;

    private Long costMs;
}
