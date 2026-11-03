package com.free.page.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.free.page.model.entity.PgPage;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface PgPageMapper extends BaseMapper<PgPage> {

    /**
     * 查询回收站（deleted = 1）。
     * <p>
     * 必须走自定义 SQL：PgPage 上有 @TableLogic，MyBatis-Plus 会给所有内建方法
     * 无条件追加 deleted = 0，用 LambdaQueryWrapper 再拼 deleted = 1 只会得到
     * "deleted = 0 AND deleted = 1" 的恒空结果集。
     */
    @Select("""
            <script>
            SELECT * FROM pg_page WHERE deleted = 1
            <if test="keyword != null and keyword != ''">
                AND name LIKE CONCAT('%', #{keyword}, '%')
            </if>
            <if test="status != null and status != ''">
                AND status = #{status}
            </if>
            <if test="moduleId != null">
                AND module_id = #{moduleId}
            </if>
            ORDER BY updated_at DESC
            </script>
            """)
    IPage<PgPage> selectDeletedPage(IPage<PgPage> page,
                                    @Param("keyword") String keyword,
                                    @Param("status") String status,
                                    @Param("moduleId") Long moduleId);

    /**
     * 按 id 查询（含已逻辑删除的行）。
     * selectById 会被 @TableLogic 追加 deleted = 0，永远查不到回收站里的页面。
     */
    @Select("SELECT * FROM pg_page WHERE id = #{id}")
    PgPage selectByIdIncludeDeleted(@Param("id") Long id);

    /**
     * 从回收站恢复。
     * updateById 同样带 deleted = 0 条件，对已删除行影响 0 行且不抛异常，
     * 因此必须用自定义 UPDATE 绕过，并用影响行数判断是否真的恢复了。
     */
    @Update("UPDATE pg_page SET deleted = 0 WHERE id = #{id} AND deleted = 1")
    int restoreById(@Param("id") Long id);
}
