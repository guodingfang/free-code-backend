package com.free.system.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 访问统计实体（按天）
 * <p>
 * 本表主键是 {@code date}（见 sql/V1__init_system.sql:104），而本类不像其它实体那样继承 BaseEntity，
 * 所以主键必须在这里显式标注。MyBatis-Plus 识别主键只有两条路：{@code @TableId} 注解，
 * 或名为 {@code id} 的字段；两者都没有时它会在启动阶段直接跳过
 * {@code selectById/updateById/deleteById} 的注入（启动日志会打
 * "Not found @TableId annotation, Cannot use Mybatis-Plus 'xxById' Method"），
 * 运行期调用这些方法报 {@code BindingException: Invalid bound statement}。
 * <p>
 * {@code type = IdType.INPUT} 不可省：全局配置是 {@code id-type: assign_id}，
 * 留空会落回全局策略，去给 LocalDate 生成雪花 Long。
 */
@Data
@TableName("stat_visit")
public class StatVisit implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 统计日期，主键，由应用侧传入（非自增） */
    @TableId(value = "date", type = IdType.INPUT)
    private LocalDate date;

    private Integer visits;
    private LocalDateTime updatedAt;
}
