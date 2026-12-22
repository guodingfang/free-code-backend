package com.free.page.model.vo;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 页面元数据视图对象（对齐前端 PageMeta）
 */
@Data
@Builder
public class PageMetaVO {

    private String id;
    private String name;
    private String description;
    private String status;
    /** 工作副本当前版本号（pg_page.version） */
    /** 语义化版本号（1.0.x） */
    private String version;
    /** 创建者用户 ID（字符串化，前端按字符串处理） */
    private String authorId;
    private String author;
    private String previewImg;
    private String moduleId;
    private String moduleName;
    /** 访问路径原文（保留大小写）；null 表示只能用 /&lt;pageId&gt; 访问 */
    private String path;
    private Integer deleted;
    /**
     * 各环境当前部署指针，顺序固定 test → pre → prod；未部署的环境不返回。
     * 仅列表接口填充（单页操作返回的 PageMeta 该字段为 null）。
     */
    private List<PageEnvVO> envs;
    /**
     * 本次发布实际部署到的环境名（按 test → pre → prod 排序）。
     * 仅 publish 响应填充；其它接口为 null。
     */
    private List<String> deployedEnvs;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
