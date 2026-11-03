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
    private Integer version;
    private String operator;
    private LocalDateTime deployedAt;
}
