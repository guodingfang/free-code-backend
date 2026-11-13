package com.free.knowledge.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.free.knowledge.model.entity.RqTask;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

@Mapper
public interface RqTaskMapper extends BaseMapper<RqTask> {

    @Select("""
            SELECT * FROM rq_task
            WHERE status = 'queued' AND next_run_at <= #{now}
            ORDER BY priority DESC, id ASC
            LIMIT 1
            FOR UPDATE SKIP LOCKED
            """)
    RqTask claimOne(@Param("now") LocalDateTime now);

    @Update("""
            UPDATE rq_task
            SET status = 'queued', lease_owner = NULL, lease_until = NULL,
                last_error = 'lease expired', updated_at = NOW()
            WHERE status = 'running' AND lease_until IS NOT NULL AND lease_until < #{now}
            """)
    int recoverExpired(@Param("now") LocalDateTime now);
}
