package com.free.knowledge.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

/**
 * 内部指标解析：按 code 列表或关键词返回指标定义，供 free-ai 注入规划 / 生成上下文。
 */
@Data
@Schema(description = "指标解析请求")
public class MetricResolveDTO {

    @Schema(description = "指标 code 列表（大写，最多 20 个）")
    private List<String> codes;

    @Schema(description = "关键词；codes 为空时按 name / definition 模糊匹配")
    private String query;

    @Schema(description = "模块过滤")
    private Long moduleId;

    @Schema(description = "返回条数上限，默认 10，最大 50")
    private Integer limit;
}
