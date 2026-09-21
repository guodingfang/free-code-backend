package com.free.system.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 系统设置实体（单行表，id 恒为 1）
 */
@Data
@TableName("sys_settings")
public class SysSettings implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Integer id;
    private String siteName;
    private String logo;
    private String footer;
    private Integer enableRegister;
    private Integer enableReview;
    private String theme;
    private String language;
    private String icp;
    private LocalDateTime updatedAt;
}
