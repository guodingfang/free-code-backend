package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * Confluence 可用性探测结果（只读）。
 * <p>
 * 不返回 token，也不发起上游请求；{@code reason} 是第一条未满足的配置项说明。
 */
@Data
@Schema(description = "Confluence 可用性")
public class ConfluenceStatusVO {

    /** 配置开关是否打开 */
    private Boolean enabled;

    /** 所有必需配置是否齐备（base-url / token / host-allowlist / host 命中） */
    private Boolean configured;

    /** 未就绪原因；configured=true 时为 null */
    private String reason;

    /** base-url 的 host（不含端口 / 路径）；未配置时为 null */
    private String baseUrlHost;

    /** 允许访问的 host 列表（用于前端对 pageUrl 做预校验） */
    private List<String> allowedHosts = new ArrayList<>();
}
