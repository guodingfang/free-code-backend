package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 语雀可用性探测结果（只读）。
 * <p>
 * 不返回 Cookie，也不发起上游请求；{@code reason} 是第一条未满足的配置项说明。
 */
@Data
@Schema(description = "语雀可用性")
public class YuqueStatusVO {

    /** 配置开关是否打开 */
    private Boolean enabled;

    /** 所有必需配置是否齐备（base-url / cookie / host-allowlist / host 命中） */
    private Boolean configured;

    /** 未就绪原因；configured=true 时为 null */
    private String reason;

    /** base-url 的 host（不含端口 / 路径）；未配置时为 null */
    private String baseUrlHost;

    /** 允许访问的 host 列表 */
    private List<String> allowedHosts = new ArrayList<>();

    /**
     * 当前配置的知识库 namespace；未配置为 null。
     * <p>
     * 取自配置而非实时解析：本接口承诺「不发起上游请求」，
     * 因此未显式配置 book-id 时 bookId 为 null，前端应显示「自动解析」而不是报错。
     */
    private String namespace;

    /** 当前配置的 bookId；未显式配置时为 null（服务端会在同步时自动解析） */
    private Long bookId;

    /** 当前同步范围限定的目录节点；null 表示整库 */
    private String tocRootUuid;
}
