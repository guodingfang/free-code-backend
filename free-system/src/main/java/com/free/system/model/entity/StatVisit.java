package com.free.system.model.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 访问统计实体（按天）
 */
@Data
@TableName("stat_visit")
public class StatVisit implements Serializable {

    private static final long serialVersionUID = 1L;

    private LocalDate date;
    private Integer visits;
    private LocalDateTime updatedAt;
}
