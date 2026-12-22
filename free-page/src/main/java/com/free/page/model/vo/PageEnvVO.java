package com.free.page.model.vo;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 页面环境部署信息（page + env → version）
 */
@Data
@Builder
public class PageEnvVO {

    private String pageId;
    private String env;
    /** 语义化版本号（1.0.x） */
    private String version;
    /** 部署人用户 ID（字符串化，前端按字符串处理） */
    private String operatorId;
    private String operator;
    private LocalDateTime deployedAt;
}
