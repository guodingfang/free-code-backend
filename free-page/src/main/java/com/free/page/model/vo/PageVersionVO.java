package com.free.page.model.vo;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 页面版本记录视图对象
 */
@Data
@Builder
public class PageVersionVO {

    private String id;
    private String pageId;
    /** 语义化版本号（1.0.x） */
    private String version;
    /** 操作人用户 ID（字符串化，前端按字符串处理） */
    private String operatorId;
    private String operator;
    private String remark;
    private LocalDateTime createdAt;

    /** 当前指向该版本的环境，按 test、pre、prod 排序；未被部署时为空数组 */
    private List<String> envs;
}
