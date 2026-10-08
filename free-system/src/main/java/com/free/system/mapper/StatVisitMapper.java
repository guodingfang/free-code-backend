package com.free.system.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.free.system.model.entity.StatVisit;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDate;
import java.time.LocalDateTime;

@Mapper
public interface StatVisitMapper extends BaseMapper<StatVisit> {

    /**
     * 原子累加某天的访问量：该日期无行则插入 {@code visits = 1}，已有行则 {@code visits + 1}。
     * <p>
     * 必须走自定义 SQL，不能写成"selectById 判空 → insert/updateById"：那是读-改-写，
     * 并发下两个请求会读到同一行再互相覆盖（丢失更新）；跨天零点两个请求都判定为无行时
     * 还会双双 insert，撞 stat_visit 的 PRIMARY KEY (date) 抛重复键。
     * {@code ON DUPLICATE KEY UPDATE} 把"存在则加一"交给数据库在单条语句内完成，
     * 既不需要重试，也不需要分布式锁。
     *
     * @param date      统计日期（主键）
     * @param updatedAt 与 date 同源、取自同一时刻，避免 DB 与应用时钟不一致
     * @return 受影响行数（MySQL 语义：新插入为 1，命中重复键并更新为 2）
     */
    @Insert("""
            INSERT INTO stat_visit (`date`, `visits`, `updated_at`)
            VALUES (#{date}, 1, #{updatedAt})
            ON DUPLICATE KEY UPDATE visits = visits + 1, updated_at = #{updatedAt}
            """)
    int incrementVisit(@Param("date") LocalDate date, @Param("updatedAt") LocalDateTime updatedAt);
}
