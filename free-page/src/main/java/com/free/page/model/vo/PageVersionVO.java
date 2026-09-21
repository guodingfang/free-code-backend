package com.free.page.model.vo;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 页面版本记录视图对象
 */
@Data
@Builder
public class PageVersionVO {

    private String id;
    private String pageId;
    private Integer version;
    private String operator;
    private String remark;
    private LocalDateTime createdAt;
}
