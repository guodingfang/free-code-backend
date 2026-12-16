package com.free.page.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;

import java.util.List;

@Data
@Builder
@Schema(description = "物料功能配置（供前端口径预校验）")
public class MaterialConfigVO {

    private boolean enabled;

    /** 单文件字节上限 */
    private long maxBytes;

    /** 位图宽高乘积上限 */
    private long maxPixels;

    /** 单个物料最多标签数 */
    private int maxTags;

    /** 单个标签最大长度 */
    private int maxTagLength;

    /** 支持的物料类型及其接受的 MIME / 扩展名 */
    private List<TypeOption> types;

    @Data
    @Builder
    @AllArgsConstructor
    @Schema(description = "单个物料类型的限制")
    public static class TypeOption {

        private String type;
        private List<String> contentTypes;
        private List<String> extensions;
    }
}
