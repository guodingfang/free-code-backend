package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

@Data
@Schema(description = "语雀文档导入参数")
public class YuqueImportDTO {

    @Schema(description = "知识库命名空间，如 odbrqo/iy538z；缺省取 knowledge.yuque.namespace。"
            + "传 docUrl 时忽略此字段（以 URL 解析结果为准）")
    private String namespace;

    @Schema(description = "语雀文档链接，如 https://fxcktc.yuque.com/odbrqo/iy538z/abc123；"
            + "与 slug / docId 三选一，host 必须在白名单内")
    private String docUrl;

    @Schema(description = "文档 slug，与 docId / docUrl 至少提供一个")
    private String slug;

    @Schema(description = "文档数字 ID（优先）；与 slug / docUrl 至少提供一个")
    private String docId;

    private Long moduleId;

    @Schema(description = "requirement / design / metric / other；缺省按标题推断")
    private String docType;

    private List<String> tags;

    @Schema(description = "public / internal / confidential；缺省取 knowledge.yuque.default-sensitivity")
    private String sensitivity;
}
